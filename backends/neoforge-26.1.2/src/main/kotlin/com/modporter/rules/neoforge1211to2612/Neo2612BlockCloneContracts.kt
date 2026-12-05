package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/** Final 26.1.2 transport for clone-item hooks already classified by LegacyBlockCloneOverloadFamilies. */
internal class Neo2612BlockCloneContracts(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private data class Three(val method: MethodDeclaration, val owner: ClassOrInterfaceDeclaration)
    private data class Sensitive(val method: MethodDeclaration, val owner: ClassOrInterfaceDeclaration)

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val faces = Neo2612CloneFaces(project, mixins)
    private var used = false
    private var invokerUsed = false
    private val invokerMethod by lazy { "modporter\$${Neo2612Datagen().modId(project)}\$cloneItem" }
    private val invoker by lazy { mixins.register(project, Neo2612GeneratedMixins.Mixin(
        name = "LegacyBlockCloneInvoker",
        source = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            /** Invokes the protected native method virtually without widening its inheritance tree. */
            @Mixin(BlockBehaviour.class)
            public interface LegacyBlockCloneInvoker {
                @Invoker("getCloneItemStack")
                ItemStack $invokerMethod(LevelReader level, BlockPos pos, BlockState state, boolean includeData);
            }
        """.trimIndent() + "\n",
        target = BLOCK_BEHAVIOUR,
        targetSource = "net/minecraft/world/level/block/state/BlockBehaviour.java",
        targetSourceSha256 = "d737175c80c05a80276f994249b7a494c129d8c2e8cbd41317a7a640e422a663",
        family = "source public clone-item virtual calls"
    )) }

    init {
        val threes = mutableListOf<Three>()
        val sensitive = mutableListOf<Sensitive>()

        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "getCloneItemStack" || !hasOverride(method)) continue
            val parameters = parameterTypes(method)
            if (parameters != listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE) &&
                parameters != listOf(BLOCK_STATE, HIT_RESULT, LEVEL_READER, BLOCK_POS, PLAYER)) continue
            val result = runCatching { method.type.resolve().describe() }.getOrElse { method.typeAsString }
            if (result != ITEM_STACK) continue
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val resolvedOwner = runCatching { method.resolve().declaringType() }
                .getOrElse { throw IllegalArgumentException("Cannot resolve annotated clone hook owner: ${method.declarationAsString}", it) }
            if (!isA(resolvedOwner, BLOCK_BEHAVIOUR)) continue
            when (parameters) {
                listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE) -> threes += Three(method, owner)
                listOf(BLOCK_STATE, HIT_RESULT, LEVEL_READER, BLOCK_POS, PLAYER) -> sensitive += Sensitive(method, owner)
            }
        }

        val threeSignatures = threes.mapNotNullTo(mutableSetOf()) { runCatching { it.method.resolve().qualifiedSignature }.getOrNull() }
        val threeDataNames = IdentityHashMap<MethodDeclaration, String>()
        for (entry in threes) threeDataNames[entry.method] = freshName(entry.method, "includeData")
        val sourceTypeNames = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .mapNotNullTo(mutableSetOf()) { runCatching { it.resolve().qualifiedName }.getOrNull() }
        val sensitiveSignatures = sensitive.mapNotNullTo(mutableSetOf()) { runCatching { it.method.resolve().qualifiedSignature }.getOrNull() }
        val forwarded = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        val faceForwarders = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        val dataNames = IdentityHashMap<MethodDeclaration, String>()

        for (entry in sensitive) {
            val hit = entry.method.getParameter(1)
            val body = entry.method.body.orElseThrow()
            val unit = entry.method.findCompilationUnit().orElseThrow()
            val params = entry.method.parameters.map { it.nameAsString }
            val data = freshName(entry.method, "includeData")
            dataNames[entry.method] = data
            val consumed = java.util.Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
            for (call in body.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getCloneItemStack" || call.scope.isEmpty) continue
                val arguments = call.arguments.map { (it as? NameExpr)?.nameAsString }
                val block = arguments == params
                val state = arguments == params.drop(1)
                if (!block && !state) continue
                val source = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (source.returnType.describe() != ITEM_STACK) continue
                val owner = source.declaringType()
                val target = when {
                    block && parameters(source) == listOf(BLOCK_STATE, HIT_RESULT, LEVEL_READER, BLOCK_POS, PLAYER) &&
                        (owner.qualifiedName == "net.neoforged.neoforge.common.extensions.IBlockExtension" || isA(owner, BLOCK_BEHAVIOUR)) ->
                        listOf(params[2], params[3], params[0], data, params[4])
                    state && parameters(source) == listOf(HIT_RESULT, LEVEL_READER, BLOCK_POS, PLAYER) &&
                        owner.qualifiedName == "net.neoforged.neoforge.common.extensions.IBlockStateExtension" ->
                        listOf(params[3], params[2], data, params[4])
                    else -> continue
                }
                forwarded += call
                consumed += call.getArgument(if (block) 1 else 0).asNameExpr()
                if (call.scope.orElseThrow() !is SuperExpr) faceForwarders += entry.owner
                add(unit) {
                    call.arguments = com.github.javaparser.ast.NodeList(target.map(::NameExpr))
                }
            }
            val hitReads = body.findAll(NameExpr::class.java).filter { it.nameAsString == hit.nameAsString && it !in consumed }
            if (hitReads.isNotEmpty()) add(unit, faces.bind(entry.owner, entry.method, hitReads, freshName(entry.method, "modporterPickFace")))
            require(entry.owner.methods.none { it !== entry.method && it.nameAsString == "getCloneItemStack" &&
                parameterTypes(it) == listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE, "boolean", PLAYER) }) {
                "Player-sensitive clone transport collides with the target hook: ${entry.method.declarationAsString}"
            }
        }
        if (faces.isUsed()) faceForwarders.forEach(faces::attach)
        for (entry in threes) require(entry.owner.methods.none { it !== entry.method && it.nameAsString == "getCloneItemStack" &&
            parameterTypes(it) == listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE, "boolean") }) {
            "Clone transport collides with the target four-argument hook: ${entry.method.declarationAsString}"
        }

        for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getCloneItemStack" }) {
                val target = runCatching { reference.resolve() }.getOrNull()
                val affected = when {
                    target != null -> target.qualifiedSignature in sensitiveSignatures ||
                        target.qualifiedSignature in threeSignatures || legacyThree(target)
                    else -> blockReceiver(reference.scope)
                }
                require(!affected) {
                    "Legacy clone method references cannot supply the inserted or reordered 26.1.2 arguments: $reference"
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getCloneItemStack" || call in forwarded) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (call.arguments.size == 5) {
                    val oldArguments = resolved == null && argumentsMatch(call, listOf(BLOCK_STATE, HIT_RESULT, LEVEL_READER, BLOCK_POS, PLAYER))
                    val unresolvedOwned = resolved == null && oldArguments && call.scope.isEmpty &&
                        call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { owner -> sensitive.any { it.owner === owner } } == true
                    val affected = resolved != null && resolved.qualifiedSignature in sensitiveSignatures ||
                        unresolvedOwned || resolved == null && oldArguments && call.scope.orElse(null)?.let(::blockReceiver) == true
                    require(!affected) {
                        "Direct callers of the HitResult-sensitive clone hook cannot reconstruct target packet context: $call"
                    }
                    continue
                }
                if (call.arguments.size != 3) continue
                val oldArguments = resolved == null && argumentsMatch(call, listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE))
                val unresolvedOwned = resolved == null && oldArguments && call.scope.isEmpty &&
                    call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { owner -> threes.any { it.owner === owner } } == true
                val unresolvedNative = resolved == null && oldArguments && call.scope.orElse(null)?.let(::blockReceiver) == true
                if (unresolvedNative) require(!projectReceiverDeclaresOldThree(call.scope.orElseThrow())) {
                    "Unresolved project getCloneItemStack overload cannot be assumed to be the native source hook: $call"
                }
                val match = when {
                    resolved != null && resolved.qualifiedSignature in threeSignatures -> true
                    resolved != null -> legacyThree(resolved)
                    else -> unresolvedOwned || unresolvedNative
                }
                if (!match) continue
                val superScope = call.scope.orElse(null) as? SuperExpr
                if (superScope != null) {
                    require(!superScope.typeName.isPresent) {
                        "Qualified super.getCloneItemStack(LevelReader, BlockPos, BlockState) has no proven target transport: $call"
                    }
                    val enclosingThree = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        ?.let { candidate -> threes.firstOrNull { it.method === candidate } }
                    val directThree = enclosingThree != null && generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .takeWhile { it !== enclosingThree.method }
                        .none { it is TypeDeclaration<*> || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
                    require(directThree) {
                        "super.getCloneItemStack(LevelReader, BlockPos, BlockState) outside an overriding three-argument clone hook has no proven target transport: $call"
                    }
                    val owner = enclosingThree!!.owner.resolve()
                    var ancestor = runCatching { owner.asClass().superClass.orElse(null) }.getOrNull()
                    while (ancestor != null) {
                        val ancestorDecl = ancestor.typeDeclaration.orElse(null)
                            ?: throw IllegalArgumentException("Cannot resolve superclass of ${owner.qualifiedName} for super.getCloneItemStack: $call")
                        val ancestorName = ancestorDecl.qualifiedName
                        val oldThreeOnAncestor = ancestorDecl.declaredMethods.filter { legacyThreeShape(it) }
                        if (ancestorName in sourceTypeNames) {
                            require(oldThreeOnAncestor.all { it.qualifiedSignature in threeSignatures }) {
                                "Project superclass ${ancestorName} three-argument getCloneItemStack has no target includeData parameter: $call"
                            }
                        } else if (!ancestorName.startsWith("net.minecraft.")) {
                            require(oldThreeOnAncestor.isEmpty()) {
                                "Non-Minecraft dependency superclass ${ancestorName} three-argument getCloneItemStack has no proven target transport: $call"
                            }
                        }
                        ancestor = runCatching { ancestorDecl.asClass().superClass.orElse(null) }.getOrNull()
                    }
                    used = true
                    add(unit) {
                        call.addArgument(NameExpr(threeDataNames.getValue(enclosingThree.method)))
                    }
                    continue
                }
                val receiver = call.scope.orElse(null) ?: run {
                    val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                    require(isA(owner.resolve(), BLOCK_BEHAVIOUR) && generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .takeWhile { it !== owner }.none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) {
                        "Implicit outer clone receiver needs a qualified source owner: $call"
                    }
                    ThisExpr()
                }
                val bridge = invoker
                invokerUsed = true
                used = true
                add(unit) {
                    if (call.scope.isPresent) call.setScope(NameExpr("modporterDetachedCloneReceiver"))
                    val cast = CastExpr(StaticJavaParser.parseType(bridge), EnclosedExpr(
                        CastExpr(StaticJavaParser.parseType("java.lang.Object"), receiver)))
                    call.setScope(EnclosedExpr(cast))
                    call.setName(invokerMethod)
                    call.addArgument(BooleanLiteralExpr(false))
                }
            }
        }

        for (entry in threes) {
            used = true
            val name = threeDataNames.getValue(entry.method)
            add(entry.method.findCompilationUnit().orElseThrow()) {
                entry.method.addParameter(Parameter(StaticJavaParser.parseType("boolean"), name))
            }
        }
        for (entry in sensitive) {
            used = true
            val name = dataNames.getValue(entry.method)
            add(entry.method.findCompilationUnit().orElseThrow()) {
                val state = entry.method.getParameter(0)
                val level = entry.method.getParameter(2)
                val pos = entry.method.getParameter(3)
                val player = entry.method.getParameter(4)
                entry.method.parameters.clear()
                entry.method.parameters.add(level)
                entry.method.parameters.add(pos)
                entry.method.parameters.add(state)
                entry.method.parameters.add(Parameter(StaticJavaParser.parseType("boolean"), name))
                entry.method.parameters.add(player)
            }
        }

    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = faces.lateActions(unit)

    fun printed(unit: CompilationUnit, text: String): String = faces.printed(unit, text)

    fun generated(): Map<Path, String> = faces.generated()

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(ReportNote(
        "Legacy block clone hooks",
        "Annotated clone hooks retain their source item selection. Three-argument calls append includeData=false and exact " +
            "super forwarding uses the new packet signature. " +
            (if (faces.isUsed()) "A negotiated optional payload carries the clicked face for source blocks that read it. The native server handler retains its reach, chunk and data-copy checks. " else "") +
            (if (invokerUsed) "A source-hash-bound invoker preserves virtual dispatch through the protected target method." else "")
    ))

    private fun legacyThree(method: ResolvedMethodDeclaration): Boolean = method.name == "getCloneItemStack" &&
        !method.isStatic && method.returnType.describe() == ITEM_STACK &&
        parameters(method) == listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE) && isA(method.declaringType(), BLOCK_BEHAVIOUR)

    private fun argumentsMatch(call: MethodCallExpr, expected: List<String>): Boolean =
        call.arguments.size == expected.size && call.arguments.zip(expected).all { (argument, qualified) ->
            val type = runCatching { argument.calculateResolvedType() }.getOrElse {
                throw IllegalArgumentException("Cannot resolve clone call argument type for $argument", it)
            }
            isA(type, qualified)
        }

    private fun blockReceiver(scope: Expression): Boolean {
        val type = runCatching { scope.calculateResolvedType() }.getOrElse {
            throw IllegalArgumentException("Cannot resolve possible clone receiver $scope", it)
        }
        return isA(type, BLOCK)
    }

    private fun projectReceiverDeclaresOldThree(scope: Expression): Boolean {
        val type = runCatching { scope.calculateResolvedType() }.getOrElse {
            throw IllegalArgumentException("Cannot resolve possible project clone receiver $scope", it)
        }
        if (!type.isReferenceType) return false
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return false
        return declaration.declaredMethods.any { method -> legacyThreeShape(method) }
    }

    private fun legacyThreeShape(method: ResolvedMethodDeclaration): Boolean = method.name == "getCloneItemStack" &&
        !method.isStatic && method.returnType.describe() == ITEM_STACK &&
        parameters(method) == listOf(LEVEL_READER, BLOCK_POS, BLOCK_STATE)

    private fun parameterTypes(method: MethodDeclaration): List<String> = method.parameters.map { parameter ->
        runCatching { parameter.type.resolve().describe() }.getOrElse { parameter.typeAsString }
    }

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    private fun isA(type: com.github.javaparser.resolution.types.ResolvedType, qualified: String): Boolean {
        if (!type.isReferenceType) return false
        val reference = type.asReferenceType()
        return reference.qualifiedName == qualified || reference.allAncestors.any { it.qualifiedName == qualified }
    }

    private fun hasOverride(method: MethodDeclaration): Boolean = method.annotations.any { it.nameAsString.substringAfterLast('.') == "Override" }

    private fun freshName(method: MethodDeclaration, base: String): String {
        val used = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var candidate = base
        while (candidate in used) candidate += "_"
        return candidate
    }

    companion object {
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
        private const val LEVEL_READER = "net.minecraft.world.level.LevelReader"
        private const val BLOCK_POS = "net.minecraft.core.BlockPos"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val HIT_RESULT = "net.minecraft.world.phys.HitResult"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        val names = listOf("getCloneItemStack", BLOCK_BEHAVIOUR)
    }
}
