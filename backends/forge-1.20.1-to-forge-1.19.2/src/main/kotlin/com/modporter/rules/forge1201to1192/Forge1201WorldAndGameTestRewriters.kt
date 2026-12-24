package com.modporter.rules.forge1201to1192

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * SDK-verified Forge 1.20.1 -> Forge 1.19.2 rules and honest missing-primitive boundaries for:
 *  - Fixed-biome `ChunkGenerator` subclasses (`ChunkGeneratorStructureState` -> `StructureSet` + `commonCodec`)
 *  - `WorldData.worldGenOptions().<scalar>()` -> `worldGenSettings().<scalar>()` (scalar reads only)
 *  - `ServerLevel.getDragonFight()` -> `dragonFight()` (read-only)
 *  - `GameTestHelper.makeMockSurvivalPlayer()` -> anonymous `Player` with `isCreative()=false`/`isSpectator()=false`
 *  - Synthetic GameTest 3-arg `new ServerPlayer(server, level, profile)` -> 4-arg `(..., null)`
 *  - Explicit fail-closed `RuleRefusal`s for genuine 1.19.2 SDK absences (never approximated or deleted):
 *      - `MobSpawnEvent.FinalizeSpawn.setSpawnCancelled(true)`
 *      - `LevelChunk.initializeLightSources()` (zero-arg)
 *      - `EndDragonFight.skipArenaLoadedCheck()` (zero-arg)
 *      - `ServerLevel.getRandomSequences()` (zero-arg)
 */
internal object Forge1201WorldAndGameTestRewriters {
    const val RULE_FIXED_BIOME_GENERATOR = "forge1201-1192.fixed-biome-generator"
    const val RULE_WORLDGEN_SCALARS = "forge1201-1192.worldgen-scalars"
    const val RULE_DRAGON_FIGHT_READ = "forge1201-1192.dragon-fight-read"
    const val RULE_GAMETEST_SURVIVAL_PLAYER = "forge1201-1192.gametest-survival-player"
    const val RULE_SPAWN_CANCELLATION = "forge1201-1192.spawn-cancellation"
    const val RULE_WORLD_CALL_BOUNDARY = "forge1201-1192.world-call-boundary"

    private const val CHUNK_GEN_FQN = "net.minecraft.world.level.chunk.ChunkGenerator"
    private const val STRUCT_STATE_FQN = "net.minecraft.world.level.chunk.ChunkGeneratorStructureState"
    private const val STRUCT_SET_FQN = "net.minecraft.world.level.levelgen.structure.StructureSet"
    private const val CORE_REGISTRY_1192 = "net.minecraft.core.Registry"
    private const val SERVER_LEVEL_FQN = "net.minecraft.server.level.ServerLevel"
    private const val WORLD_DATA_FQN = "net.minecraft.world.level.storage.WorldData"
    private const val BLOCK_STATE_FQN = "net.minecraft.world.level.block.state.BlockState"
    private const val LEVEL_CHUNK_FQN = "net.minecraft.world.level.chunk.LevelChunk"
    private const val DRAGON_FIGHT_FQN = "net.minecraft.world.level.dimension.end.EndDragonFight"
    private const val MOB_SPAWN_EVENT_FQN = "net.minecraftforge.event.entity.living.MobSpawnEvent"
    private const val FINALIZE_SPAWN_FQN = "$MOB_SPAWN_EVENT_FQN.FinalizeSpawn"
    private const val SUBSCRIBE_EVENT_FQN = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val GAMETEST_HELPER_FQN = "net.minecraft.gametest.framework.GameTestHelper"
    private const val GAMETEST_HOLDER_FQN = "net.minecraftforge.gametest.GameTestHolder"
    private const val SERVER_PLAYER_FQN = "net.minecraft.server.level.ServerPlayer"
    private const val PLAYER_FQN = "net.minecraft.world.entity.player.Player"
    private const val USE_BLOCK_HELPER = "modporter\$useBlock"
    private const val USE_BLOCK_HELPER_SOURCE = """
    private static void $USE_BLOCK_HELPER(
            net.minecraft.gametest.framework.GameTestHelper h,
            net.minecraft.core.BlockPos rel,
            net.minecraft.world.entity.player.Player player,
            net.minecraft.world.phys.BlockHitResult hit) {
        net.minecraft.core.BlockPos abs = h.absolutePos(rel);
        net.minecraft.world.level.block.state.BlockState state = h.getLevel().getBlockState(abs);
        net.minecraft.world.InteractionResult res = state.use(h.getLevel(), player, net.minecraft.world.InteractionHand.MAIN_HAND, hit);
        if (!res.consumesAction()) {
            net.minecraft.world.item.context.UseOnContext ctx = new net.minecraft.world.item.context.UseOnContext(player, net.minecraft.world.InteractionHand.MAIN_HAND, hit);
            player.getItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND).useOn(ctx);
        }
    }
    """
    private const val SURVIVAL_HELPER = "modporter\$survivalActor"

    private val WORLDGEN_SCALARS = setOf("seed", "generateStructures", "generateBonusChest")

    private val SURVIVAL_HELPER_SOURCE = """
    private static net.minecraft.world.entity.player.Player $SURVIVAL_HELPER(net.minecraft.gametest.framework.GameTestHelper source) {
        return new net.minecraft.world.entity.player.Player(source.getLevel(), net.minecraft.core.BlockPos.ZERO, 0.0F,
                new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "test-mock-player"), null) {
            @java.lang.Override public boolean isSpectator() { return false; }
            @java.lang.Override public boolean isCreative() { return false; }
        };
    }
    """.trimIndent()

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

    data class FixedBiomeGeneratorSpec(
        val simpleName: String,
        val qualifiedName: String,
        val file: Path,
    )

    private fun hasImport(unit: CompilationUnit, fqn: String): Boolean =
        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }

    private fun ensureImport(unit: CompilationUnit, fqn: String) {
        if (!hasImport(unit, fqn)) unit.addImport(fqn)
    }

    private fun isShadowedType(unit: CompilationUnit, simpleName: String): Boolean =
        unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simpleName }

    private fun resolveRefTypeFqn(expr: Expression): String? = runCatching {
        val t = expr.calculateResolvedType()
        if (t.isReferenceType) t.asReferenceType().qualifiedName else null
    }.getOrNull()

    private fun isSubtype(fqn: String?, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean {
        if (fqn == null) return false
        return fqn == ancestor || sdkIndex?.isSubtype(fqn, ancestor) == true
    }

    /**
     * Per-file rewrites and fail-closed boundary checks.
     */
    fun rewrite(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        @Suppress("UNUSED_PARAMETER") projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val srcIdx = sdkContext.sourceIndex
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var changed = false

        // 1. WorldData.worldGenOptions().<scalar>() -> worldGenSettings().<scalar>()
        changed = rewriteWorldGenScalars(file, unit, srcIdx, changes, refusals) || changed

        // 2. ServerLevel.getDragonFight() -> dragonFight() (read-only)
        changed = rewriteDragonFightReads(file, unit, srcIdx, changes) || changed

        // 3. GameTestHelper.makeMockSurvivalPlayer() & synthetic 3-arg ServerPlayer(...)
        changed = rewriteGameTestPlayers(file, unit, changes, refusals) || changed

        // 4. Honest boundary refusal: MobSpawnEvent.FinalizeSpawn.setSpawnCancelled(true)
        inspectSpawnCancellation(file, unit, refusals)

        // 4b. Lower 12-arg new ServerLevel(..., null | level.getRandomSequences()) -> 11-arg constructor
        changed = rewriteServerLevel12ArgCtor(file, unit, srcIdx, changes) || changed

        // 5. Honest boundary refusals for genuine 1.19.2 missing primitives
        inspectWorldCallBoundaries(file, unit, srcIdx, refusals)

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(updatedSource = unit.toString(), changes = changes, refusals = refusals)
    }

    /**
     * Rewrite a fixed-biome ChunkGenerator subclass and its proved explicit LevelStem constructor callers
     * across the parsed project units.
     */
    fun rewriteFixedBiomeGenerator(
        file: Path,
        unit: CompilationUnit,
        refusals: MutableList<RuleRefusal>,
        changes: MutableList<Change>,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): FixedBiomeGeneratorSpec? {
        if (!hasImport(unit, STRUCT_STATE_FQN) || !hasImport(unit, CHUNK_GEN_FQN)) return null
        if (isShadowedType(unit, "ChunkGeneratorStructureState") || isShadowedType(unit, "StructureSet") ||
            isShadowedType(unit, "Registry")
        ) {
            refusals += RuleRefusal(
                RULE_FIXED_BIOME_GENERATOR, file, 1,
                "ChunkGeneratorStructureState, StructureSet, or Registry is shadowed; refusing fixed-biome generator rewrite",
            )
            return null
        }
        val cls = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull() ?: return null
        if (cls.isInterface || cls.isAbstract || cls.extendedTypes.singleOrNull()?.nameAsString != "ChunkGenerator") return null
        if (unit.findAll(SimpleName::class.java).any { it.identifier in setOf("mpStructures", "mpSeed") }) {
            refusals += RuleRefusal(
                RULE_FIXED_BIOME_GENERATOR, file, 1,
                "Generated parameter name collision (mpStructures/mpSeed) in ${cls.nameAsString}",
            )
            return null
        }

        val create = cls.getMethodsByName("createStructures").singleOrNull() ?: return null
        val createRefs = cls.getMethodsByName("createReferences").singleOrNull() ?: return null
        val expectedCreateTypes = listOf(
            "RegistryAccess", "ChunkGeneratorStructureState", "StructureManager", "ChunkAccess", "StructureTemplateManager"
        )
        if (create.parameters.map { it.typeAsString } != expectedCreateTypes ||
            create.body.orElse(null)?.statements?.isEmpty() != true
        ) {
            refusals += RuleRefusal(
                RULE_FIXED_BIOME_GENERATOR, file, create.begin.map { it.line }.orElse(1),
                "Cannot migrate non-empty or non-standard createStructures override in ${cls.nameAsString} to Forge 1.19.2",
            )
            return null
        }
        if (createRefs.body.orElse(null)?.statements?.isEmpty() != true) {
            refusals += RuleRefusal(
                RULE_FIXED_BIOME_GENERATOR, file, createRefs.begin.map { it.line }.orElse(1),
                "Cannot migrate non-empty createReferences override in ${cls.nameAsString} to Forge 1.19.2",
            )
            return null
        }

        val ctor = cls.constructors.singleOrNull() ?: return null
        if (ctor.parameters.size != 1 || ctor.parameters[0].typeAsString != "Holder<Biome>") return null
        val slot = ctor.parameters[0].nameAsString
        val superStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
        if (superStmt.isThis || superStmt.arguments.size != 1) return null
        val fixedBiomeArg = superStmt.getArgument(0) as? ObjectCreationExpr ?: return null
        if (fixedBiomeArg.typeAsString != "FixedBiomeSource" || fixedBiomeArg.arguments.singleOrNull()?.toString() != slot) return null

        val codecField = cls.fields.singleOrNull { fd -> fd.variables.any { it.typeAsString == "Codec<${cls.nameAsString}>" } }
            ?: return null
        val codecVar = codecField.variables.singleOrNull() ?: return null
        val createCall = codecVar.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (createCall.nameAsString != "create" || createCall.arguments.size != 1) return null
        val lam = createCall.getArgument(0) as? LambdaExpr ?: return null
        val row = lam.parameters.singleOrNull()?.nameAsString ?: return null
        val applyCall = lam.expressionBody.orElse(null) as? MethodCallExpr ?: return null
        if (applyCall.nameAsString != "apply") return null
        val groupCall = applyCall.scope.orElse(null) as? MethodCallExpr ?: return null
        if (groupCall.nameAsString != "group" || groupCall.scope.orElse(null)?.toString() != row || groupCall.arguments.size != 1) {
            refusals += RuleRefusal(
                RULE_FIXED_BIOME_GENERATOR, file, groupCall.begin.map { it.line }.orElse(1),
                "Unsupported RecordCodecBuilder group() shape in ${cls.nameAsString}.CODEC",
            )
            return null
        }

        // Apply AST edits to the generator class with target-name collision checks
        val structSetPlan = Forge1201NameResolution.planTargetType(
            file, unit, STRUCT_SET_FQN, needExprPosition = false,
            srcSimpleBeingReplaced = "ChunkGeneratorStructureState", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val regPlan = Forge1201NameResolution.planTargetType(
            file, unit, CORE_REGISTRY_1192, needExprPosition = false, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val optPlan = Forge1201NameResolution.planTargetType(
            file, unit, "java.util.Optional", needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val rsPlan = Forge1201NameResolution.planTargetType(
            file, unit, "net.minecraft.world.level.levelgen.RandomState", needExprPosition = false, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val refusedPlan = listOf(structSetPlan, regPlan, optPlan, rsPlan).firstOrNull { it.mode == Forge1201NameResolution.TargetRefMode.REFUSE }
        if (refusedPlan != null) {
            refusals += RuleRefusal(RULE_FIXED_BIOME_GENERATOR, file, 1, refusedPlan.reason ?: "Target type ${refusedPlan.fqn} is shadowed")
            return null
        }

        unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == STRUCT_STATE_FQN }.forEach {
            if (structSetPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) it.remove() else it.setName(STRUCT_SET_FQN)
        }
        if (regPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) ensureImport(unit, CORE_REGISTRY_1192)
        if (optPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) ensureImport(unit, "java.util.Optional")
        if (rsPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) ensureImport(unit, "net.minecraft.world.level.levelgen.RandomState")

        create.parameters[1].setType(Forge1201NameResolution.parseTypeNode(rsPlan.refText))
        create.addParameter(StaticJavaParser.parseParameter("long mpSeed"))

        ctor.parameters.add(0, StaticJavaParser.parseParameter("${regPlan.refText}<${structSetPlan.refText}> mpStructures"))
        superStmt.setArguments(
            NodeList(
                NameExpr("mpStructures"),
                MethodCallExpr(Forge1201NameResolution.parseExprNode(optPlan.refText), "empty"),
                fixedBiomeArg.clone(),
            )
        )

        val commonCodecCall = MethodCallExpr(null, "commonCodec", NodeList(NameExpr(row)))
        groupCall.setScope(commonCodecCall)
        groupCall.setName("and")

        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val fqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
        changes += Change(
            file, cls.begin.map { it.line }.orElse(1),
            "Backport fixed-biome ChunkGenerator ${cls.nameAsString} to 1.19.2 StructureSet registry + commonCodec",
            "ChunkGeneratorStructureState", "Registry<StructureSet> + RandomState", Confidence.HIGH, RULE_FIXED_BIOME_GENERATOR,
        )
        return FixedBiomeGeneratorSpec(cls.nameAsString, fqn, file)
    }

    /**
     * Rewrite explicit `new MyGen(biome)` call sites inside `LevelStem(dim, new MyGen(biome))`
     * right after `Holder<Biome> biome = server.registryAccess().registryOrThrow(...).getHolderOrThrow(...)`.
     * Returns true if `unit` was modified.
     */
    fun rewriteFixedBiomeGeneratorCallers(
        file: Path,
        unit: CompilationUnit,
        spec: FixedBiomeGeneratorSpec,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        if (file == spec.file) return false
        val creations = unit.findAll(ObjectCreationExpr::class.java).filter {
            it.type.nameAsString == spec.simpleName && it.arguments.size == 1 && it.scope.isEmpty
        }
        if (creations.isEmpty()) return false
        if (!hasImport(unit, spec.qualifiedName) &&
            unit.packageDeclaration.map { it.nameAsString }.orElse("") != spec.qualifiedName.substringBeforeLast('.', "")
        ) {
            return false
        }
        var changed = false
        for (creation in creations) {
            val line = creation.begin.map { it.line }.orElse(1)
            val arg = creation.getArgument(0) as? NameExpr
            val stem = creation.parentNode.orElse(null) as? ObjectCreationExpr
            val stemVar = stem?.parentNode?.orElse(null) as? VariableDeclarator
            val stemDecl = stemVar?.parentNode?.orElse(null) as? VariableDeclarationExpr
            val stemStmt = stemDecl?.parentNode?.orElse(null) as? ExpressionStmt
            val body = stemStmt?.parentNode?.orElse(null) as? BlockStmt
            if (arg == null || stem == null || stem.type.nameAsString != "LevelStem" ||
                stem.arguments.size != 2 || stem.getArgument(1) !== creation || body == null
            ) {
                refusals += RuleRefusal(
                    RULE_FIXED_BIOME_GENERATOR, file, line,
                    "Cannot prove StructureSet registry context for ${spec.simpleName} construction",
                )
                continue
            }
            val idx = body.statements.indexOf(stemStmt)
            if (idx <= 0) {
                refusals += RuleRefusal(
                    RULE_FIXED_BIOME_GENERATOR, file, line,
                    "Missing preceding biome registry lookup before ${spec.simpleName} construction",
                )
                continue
            }
            val prior = body.statements[idx - 1] as? ExpressionStmt
            val priorVar = (prior?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull()
            val getHolderCall = priorVar?.initializer?.orElse(null) as? MethodCallExpr
            val regCall = getHolderCall?.scope?.orElse(null) as? MethodCallExpr
            val accessCall = regCall?.scope?.orElse(null) as? MethodCallExpr
            if (priorVar == null || priorVar.nameAsString != arg.nameAsString ||
                getHolderCall?.nameAsString != "getHolderOrThrow" ||
                regCall?.nameAsString != "registryOrThrow" ||
                accessCall?.nameAsString != "registryAccess" || !accessCall.arguments.isEmpty() ||
                accessCall.scope.isEmpty
            ) {
                refusals += RuleRefusal(
                    RULE_FIXED_BIOME_GENERATOR, file, line,
                    "Cannot capture registryAccess() once for ${spec.simpleName} construction",
                )
                continue
            }
            val receiver = accessCall.scope.get().clone()
            val mpAccessName = "mpAccess"
            if (body.findAll(SimpleName::class.java).any { it.identifier == mpAccessName }) {
                refusals += RuleRefusal(
                    RULE_FIXED_BIOME_GENERATOR, file, line,
                    "Local name mpAccess already exists in scope for ${spec.simpleName} construction",
                )
                continue
            }
            ensureImport(unit, CORE_REGISTRY_1192)
            accessCall.replace(NameExpr(mpAccessName))
            val captureStmt = StaticJavaParser.parseStatement("final var $mpAccessName = $receiver.registryAccess();")
            body.statements.add(idx - 1, captureStmt)
            val structRegArg = MethodCallExpr(
                NameExpr(mpAccessName), "registryOrThrow",
                NodeList(FieldAccessExpr(NameExpr("Registry"), "STRUCTURE_SET_REGISTRY"))
            )
            creation.arguments.add(0, structRegArg)
            changes += Change(
                file, line,
                "Pass captured Registry<StructureSet> to ${spec.simpleName} constructor for Forge 1.19.2",
                "new ${spec.simpleName}(${arg.nameAsString})",
                "new ${spec.simpleName}($mpAccessName.registryOrThrow(Registry.STRUCTURE_SET_REGISTRY), ${arg.nameAsString})",
                Confidence.HIGH, RULE_FIXED_BIOME_GENERATOR,
            )
            changed = true
        }
        return changed
    }

    private fun rewriteWorldGenScalars(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var changed = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "worldGenOptions" || call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            val ownerFqn = resolveRefTypeFqn(scope)
            val provenWorldData = isSubtype(ownerFqn, WORLD_DATA_FQN, srcIdx) ||
                (ownerFqn == null && scope is MethodCallExpr && scope.nameAsString == "getWorldData" &&
                    (hasImport(unit, "net.minecraft.server.MinecraftServer") || hasImport(unit, WORLD_DATA_FQN)))
            if (!provenWorldData) continue
            val parent = call.parentNode.orElse(null) as? MethodCallExpr
            if (parent != null && parent.scope.orElse(null) === call &&
                parent.nameAsString in WORLDGEN_SCALARS && parent.arguments.isEmpty()
            ) {
                call.setName("worldGenSettings")
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite WorldData.worldGenOptions().${parent.nameAsString}() -> worldGenSettings().${parent.nameAsString}()",
                    "worldGenOptions()", "worldGenSettings()", Confidence.HIGH, RULE_WORLDGEN_SCALARS,
                )
                changed = true
            } else {
                refusals += RuleRefusal(
                    RULE_WORLDGEN_SCALARS, file, call.begin.map { it.line }.orElse(1),
                    "WorldData.worldGenOptions() escapes without a scalar read; cannot safely alias to WorldGenSettings on Forge 1.19.2",
                )
            }
        }
        return changed
    }

    private fun rewriteDragonFightReads(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getDragonFight" || call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            val ownerFqn = resolveRefTypeFqn(scope)
            if (isSubtype(ownerFqn, SERVER_LEVEL_FQN, srcIdx)) {
                call.setName("dragonFight")
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite ServerLevel.getDragonFight() -> dragonFight()",
                    "getDragonFight()", "dragonFight()", Confidence.HIGH, RULE_DRAGON_FIGHT_READ,
                )
                changed = true
            }
        }
        return changed
    }

    private fun rewriteGameTestPlayers(
        file: Path,
        unit: CompilationUnit,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var changed = false
        val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
        val isGameTestClass = hasImport(unit, GAMETEST_HOLDER_FQN) &&
            primaryClass?.annotations?.any { it.name.identifier == "GameTestHolder" } == true

        // A. GameTestHelper.makeMockSurvivalPlayer() -> anonymous Player helper
        val hasGameTestHelperImport = hasImport(unit, GAMETEST_HELPER_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.gametest.framework" }
        if (hasGameTestHelperImport && !isShadowedType(unit, "GameTestHelper")) {
            var needsHelper = false
            var needsUseBlockHelper = false
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString == "makeMockSurvivalPlayer" && call.arguments.isEmpty()) {
                    val scope = call.scope.orElse(null) ?: continue
                    val ownerFqn = resolveRefTypeFqn(scope)
                    val provenHelper = ownerFqn == GAMETEST_HELPER_FQN ||
                        (scope is NameExpr && unit.findAll(Parameter::class.java).any {
                            it.nameAsString == scope.nameAsString && it.typeAsString.substringAfterLast('.') == "GameTestHelper"
                        })
                    if (!provenHelper) continue
                    if (primaryClass == null || isShadowedType(unit, "Player")) {
                        refusals += RuleRefusal(
                            RULE_GAMETEST_SURVIVAL_PLAYER, file, call.begin.map { it.line }.orElse(1),
                            "Cannot insert makeMockSurvivalPlayer helper (missing top-level class or Player is shadowed)",
                        )
                        continue
                    }
                    val replacement = MethodCallExpr(null, SURVIVAL_HELPER, NodeList(scope.clone()))
                    call.replace(replacement)
                    needsHelper = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Lower GameTestHelper.makeMockSurvivalPlayer() to Forge 1.19.2 anonymous survival Player helper",
                        "makeMockSurvivalPlayer()", "$SURVIVAL_HELPER(...)", Confidence.HIGH, RULE_GAMETEST_SURVIVAL_PLAYER,
                    )
                    changed = true
                } else if (call.nameAsString == "useBlock" && call.arguments.size == 3) {
                    val scope = call.scope.orElse(null) ?: continue
                    val ownerFqn = resolveRefTypeFqn(scope)
                    val provenHelper = ownerFqn == GAMETEST_HELPER_FQN ||
                        (scope is NameExpr && unit.findAll(Parameter::class.java).any {
                            it.nameAsString == scope.nameAsString && it.typeAsString.substringAfterLast('.') == "GameTestHelper"
                        })
                    if (!provenHelper || primaryClass == null) continue
                    val replacement = MethodCallExpr(
                        null, USE_BLOCK_HELPER,
                        NodeList(scope.clone(), call.getArgument(0).clone(), call.getArgument(1).clone(), call.getArgument(2).clone()),
                    )
                    call.replace(replacement)
                    needsUseBlockHelper = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Lower 3-arg GameTestHelper.useBlock(pos, player, hit) to exact 1.19.2 helper",
                        "useBlock(pos, player, hit)", "$USE_BLOCK_HELPER(...)", Confidence.HIGH, RULE_GAMETEST_SURVIVAL_PLAYER,
                    )
                    changed = true
                }
            }
            if (needsHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == SURVIVAL_HELPER }) {
                primaryClass.addMember(StaticJavaParser.parseMethodDeclaration(SURVIVAL_HELPER_SOURCE))
            }
            if (needsUseBlockHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == USE_BLOCK_HELPER }) {
                primaryClass.addMember(StaticJavaParser.parseMethodDeclaration(USE_BLOCK_HELPER_SOURCE.trimIndent()))
            }
        }

        // B. Synthetic GameTest 3-arg new ServerPlayer(server, level, profile) -> 4-arg (..., null)
        //    and 4-arg new Player(level, pos, yRot, profile) -> 5-arg (..., null) (with or without anonymous body)
        val hasPlayerImport = hasImport(unit, PLAYER_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.entity.player" }
        if (isGameTestClass && hasImport(unit, SERVER_PLAYER_FQN) && !isShadowedType(unit, "ServerPlayer")) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (creation.type.nameAsString == "ServerPlayer" && creation.arguments.size == 3 &&
                    creation.scope.isEmpty && creation.anonymousClassBody.isEmpty
                ) {
                    creation.arguments.add(NullLiteralExpr())
                    changes += Change(
                        file, creation.begin.map { it.line }.orElse(1),
                        "Add null ProfilePublicKey argument to GameTest ServerPlayer constructor for Forge 1.19.2",
                        "new ServerPlayer(server, level, profile)",
                        "new ServerPlayer(server, level, profile, null)",
                        Confidence.HIGH, RULE_GAMETEST_SURVIVAL_PLAYER,
                    )
                    changed = true
                }
            }
        }
        if (isGameTestClass && hasPlayerImport && !isShadowedType(unit, "Player")) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (creation.type.nameAsString == "Player" && creation.arguments.size == 4 && creation.scope.isEmpty) {
                    creation.arguments.add(NullLiteralExpr())
                    changes += Change(
                        file, creation.begin.map { it.line }.orElse(1),
                        "Add null ProfilePublicKey argument to GameTest Player constructor for Forge 1.19.2",
                        "new Player(level, pos, yRot, profile)",
                        "new Player(level, pos, yRot, profile, null)",
                        Confidence.HIGH, RULE_GAMETEST_SURVIVAL_PLAYER,
                    )
                    changed = true
                }
            }
        }
        return changed
    }

    private fun inspectSpawnCancellation(
        file: Path,
        unit: CompilationUnit,
        refusals: MutableList<RuleRefusal>,
    ) {
        if (!hasImport(unit, SUBSCRIBE_EVENT_FQN)) return
        val eventType = when {
            hasImport(unit, MOB_SPAWN_EVENT_FQN) && !isShadowedType(unit, "MobSpawnEvent") -> "MobSpawnEvent.FinalizeSpawn"
            hasImport(unit, FINALIZE_SPAWN_FQN) && !isShadowedType(unit, "FinalizeSpawn") -> "FinalizeSpawn"
            else -> return
        }
        for (cls in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            for (md in cls.methods) {
                if (md.annotations.none { it.nameAsString == "SubscribeEvent" }) continue
                val param = md.parameters.singleOrNull() ?: continue
                if (param.type.toString() != eventType) continue
                val receiver = param.nameAsString
                for (call in md.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString == "setSpawnCancelled" &&
                        (call.scope.orElse(null) as? NameExpr)?.nameAsString == receiver &&
                        (call.arguments.singleOrNull() as? BooleanLiteralExpr)?.value == true
                    ) {
                        refusals += RuleRefusal(
                            RULE_SPAWN_CANCELLATION, file, call.begin.map { it.line }.orElse(1),
                            "Cannot automatically preserve spawn cancellation on Forge 1.19.2: canceling FinalizeSpawn/SpecialSpawn does not prevent spawning.",
                        )
                    }
                }
            }
        }
    }

    private fun rewriteServerLevel12ArgCtor(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        changes: MutableList<Change>,
    ): Boolean {
        val hasServerLevelImport = hasImport(unit, SERVER_LEVEL_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.server.level" }
        var changed = false
        for (creation in unit.findAll(ObjectCreationExpr::class.java).toList()) {
            if (creation.arguments.size != 12 || creation.scope.isPresent || creation.anonymousClassBody.isPresent) continue
            val isServerLevel = when {
                creation.type.scope.orElse(null)?.toString() == "net.minecraft.server.level" && creation.type.nameAsString == "ServerLevel" -> true
                creation.type.scope.isEmpty && creation.type.nameAsString == "ServerLevel" && hasServerLevelImport && !isShadowedType(unit, "ServerLevel") -> true
                else -> runCatching {
                    val t = creation.calculateResolvedType()
                    t.isReferenceType && t.asReferenceType().qualifiedName == SERVER_LEVEL_FQN
                }.getOrDefault(false)
            }
            if (!isServerLevel) continue
            val lastArg = creation.getArgument(11)
            val removable = lastArg is NullLiteralExpr || (lastArg is MethodCallExpr &&
                lastArg.nameAsString == "getRandomSequences" &&
                lastArg.arguments.isEmpty() &&
                lastArg.scope.orElse(null)?.let { sc ->
                    val fqn = resolveRefTypeFqn(sc)
                    isSubtype(fqn, SERVER_LEVEL_FQN, srcIdx) ||
                        (fqn == null && sc is MethodCallExpr && sc.nameAsString == "getLevel" && sc.arguments.isEmpty())
                } == true)
            if (!removable) continue
            val line = creation.begin.map { it.line }.orElse(1)
            creation.arguments.removeAt(11)
            changes += Change(
                file, line,
                "Drop 1.20.1 trailing RandomSequences argument from 12-arg ServerLevel constructor for Forge 1.19.2",
                "new ServerLevel(..., randomSequences)",
                "new ServerLevel(...)",
                Confidence.HIGH, RULE_WORLD_CALL_BOUNDARY,
            )
            changed = true
        }
        return changed
    }

    private fun inspectWorldCallBoundaries(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        refusals: MutableList<RuleRefusal>,
    ) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            val line = call.begin.map { it.line }.orElse(1)
            when (call.nameAsString) {
                "initializeLightSources" -> {
                    val fqn = resolveRefTypeFqn(scope)
                    if (isSubtype(fqn, LEVEL_CHUNK_FQN, srcIdx)) {
                        refusals += RuleRefusal(
                            RULE_WORLD_CALL_BOUNDARY, file, line,
                            "LevelChunk.initializeLightSources() is absent on Forge 1.19.2; refusing light flag approximation",
                        )
                    }
                }
                "skipArenaLoadedCheck" -> {
                    val fqn = resolveRefTypeFqn(scope)
                    if (isSubtype(fqn, DRAGON_FIGHT_FQN, srcIdx)) {
                        refusals += RuleRefusal(
                            RULE_WORLD_CALL_BOUNDARY, file, line,
                            "EndDragonFight.skipArenaLoadedCheck() is absent on Forge 1.19.2",
                        )
                    }
                }
                "getRandomSequences" -> {
                    val fqn = resolveRefTypeFqn(scope)
                    if (isSubtype(fqn, SERVER_LEVEL_FQN, srcIdx)) {
                        refusals += RuleRefusal(
                            RULE_WORLD_CALL_BOUNDARY, file, line,
                            "ServerLevel.getRandomSequences() is absent on Forge 1.19.2",
                        )
                    }
                }
            }
        }
    }
}
