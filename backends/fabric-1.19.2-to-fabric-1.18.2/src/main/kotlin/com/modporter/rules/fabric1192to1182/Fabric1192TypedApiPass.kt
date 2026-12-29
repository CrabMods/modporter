package com.modporter.rules.fabric1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Type-safe JavaParser AST + paired-SDK bytecode backport pass for Yarn Fabric 1.19.2 -> Fabric 1.18.2.
 * Rewrites provably lossless 1.19.2 APIs to 1.18.2 equivalents and emits explicit categorized refusals
 * whenever a 1.19.2-only feature has no lossless 1.18.2 counterpart.
 */
internal class Fabric1192TypedApiPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.18.2 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.1192.text.factory-to-ctor",
        "fabric.1192.text.empty",
        "fabric.1192.text.copy-content-only",
        "fabric.1192.random.mc-to-java",
        "fabric.1192.random.mixin-target",
        "fabric.1192.mixin.private-inner-target",
        "fabric.1192.mixin.world-renderer-process-world-event",
        "fabric.1192.mixin.mc-start-integrated-server",
        "fabric.1192.mixin.client-main",
        "fabric.1192.mixin.integrated-server-init",
        "fabric.1192.mixin.background-renderer-apply-fog",
        "fabric.1192.mixin.lightmap-lvt-capture",
        "fabric.1192.dimension.record-accessors",
        "fabric.1192.game-options.getter-to-field",
        "fabric.1192.block-arg-parser",
        "fabric.1192.chunk.noise-config-sampler",
        "fabric.1192.fapi.spawn-restriction",
        "fabric.1192.fapi.datagen-tag-provider",
        "fabric.1192.fapi.default-attribute-registry",
        "fabric.1192.tool.protected-ctor",
        "fabric.1192.entity.has-passenger-predicate",
        "fabric.1192.math.helper-stream",
        "fabric.1192.gui.entry-list-render-list",
        "fabric.1192.gui.screen-clear-and-init",
        "fabric.1192.player.public-key-ctor",
        "fabric.1192.world.mixin-super-ctor",
        "fabric.1192.chat.send-message",
        "fabric.1192.chat.player-manager-broadcast",
        "fabric.1192.codec.string-identifiable",
        "fabric.1192.resource.manager-api",
        "fabric.1192.block.on-stacks-dropped",
        "fabric.1192.fapi.command-v2-to-v1",
        "fabric.1192.command.registry-access-arg",
        "fabric.1192.api.class-rename",
        "fabric.1192.api.method-rename",
        "fabric.1192.api.field-rename",
        "fabric.1192.refusal.non-lossless",
        "fabric.1192.refusal.missing-target-member",
    )

    companion object {
        private const val MC_RANDOM = "net.minecraft.util.math.random.Random"
        private const val JAVA_RANDOM = "java.util.Random"
        private const val MC_RANDOM_DESC = "Lnet/minecraft/util/math/random/Random;"
        private const val JAVA_RANDOM_DESC = "Ljava/util/Random;"
        private val MIXIN_TARGET_RX = Regex("""^L([A-Za-z0-9_$/]+);([A-Za-z0-9_<>]+)(\([^)]*\).*)$""")
        private val MIXIN_METHOD_DESC_RX = Regex("""^(?:L([A-Za-z0-9_$/]+);)?([A-Za-z0-9_<>]+)(\([^)]*\).*)$""")
        private val MIXIN_HOOK_ANN_NAMES = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
            "org.spongepowered.asm.mixin.injection.Inject",
            "org.spongepowered.asm.mixin.injection.Redirect",
            "org.spongepowered.asm.mixin.injection.ModifyArg",
            "org.spongepowered.asm.mixin.injection.ModifyArgs",
            "org.spongepowered.asm.mixin.injection.ModifyVariable",
            "org.spongepowered.asm.mixin.injection.ModifyConstant",
        )

        private val STATIC_FIELD_RENAMES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraft.util.registry.Registry" to "PAINTING_VARIANT") to "PAINTING_MOTIVE",
            ("net.minecraft.util.registry.Registry" to "PAINTING_VARIANT_KEY") to "PAINTING_MOTIVE_KEY",
        )

        private val PROTECTED_TOOL_CTORS = setOf(
            "net.minecraft.item.PickaxeItem",
            "net.minecraft.item.AxeItem",
            "net.minecraft.item.HoeItem",
        )

        private val FABRIC_TAG_PROVIDER_PATHS = mapOf(
            "ITEM" to "items",
            "BLOCK" to "blocks",
            "FLUID" to "fluids",
            "ENTITY_TYPE" to "entity_types",
            "GAME_EVENT" to "game_events",
        )

        private val SERVER_METADATA_CHAT_SIGNING_METHODS = setOf(
            "setPreviewsChat",
            "shouldPreviewChat",
            "setSecureChatEnforced",
            "isSecureChatEnforced",
        )

        private const val FAPI_CMD_V2 = "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback"
        private const val FAPI_CMD_V1 = "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback"

        private val TEXT_FACTORY_TO_CTOR = mapOf(
            "literal" to "net.minecraft.text.LiteralText",
            "translatable" to "net.minecraft.text.TranslatableText",
            "keybind" to "net.minecraft.text.KeybindText",
            "selector" to "net.minecraft.text.SelectorText",
            "score" to "net.minecraft.text.ScoreText",
        )

        private val NBT_DATA_SOURCE_TO_TEXT = mapOf(
            "net.minecraft.text.BlockNbtDataSource" to "net.minecraft.text.NbtText.BlockNbtText",
            "net.minecraft.text.EntityNbtDataSource" to "net.minecraft.text.NbtText.EntityNbtText",
            "net.minecraft.text.StorageNbtDataSource" to "net.minecraft.text.NbtText.StorageNbtText",
        )

        private val DIMENSION_RECORD_TO_GETTER = mapOf(
            "coordinateScale" to "getCoordinateScale",
            "effects" to "getEffects",
            "height" to "getHeight",
            "infiniburn" to "getInfiniburnBlocks",
            "logicalHeight" to "getLogicalHeight",
            "minY" to "getMinimumY",
            "bedWorks" to "isBedWorking",
            "natural" to "isNatural",
            "piglinSafe" to "isPiglinSafe",
            "respawnAnchorWorks" to "isRespawnAnchorWorking",
            "ultrawarm" to "isUltrawarm",
        )

        private val COMMAND_REGISTRY_ACCESS_FACTORIES = mapOf(
            "net.minecraft.command.argument.BlockStateArgumentType" to "blockState",
            "net.minecraft.command.argument.BlockPredicateArgumentType" to "blockPredicate",
            "net.minecraft.command.argument.ItemStackArgumentType" to "itemStack",
            "net.minecraft.command.argument.ItemPredicateArgumentType" to "itemPredicate",
        )

        /** 1.19.2 GameOptions SimpleOption getters -> verified 1.18.2 public GameOptions fields. */
        private val GAME_OPTIONS_GETTER_TO_FIELD = mapOf(
            "getViewDistance" to "viewDistance",
            "getSimulationDistance" to "simulationDistance",
            "getMipmapLevels" to "mipmapLevels",
            "getGamma" to "gamma",
            "getFov" to "fov",
            "getMaxFps" to "maxFps",
            "getGuiScale" to "guiScale",
            "getMouseSensitivity" to "mouseSensitivity",
            "getEntityDistanceScaling" to "entityDistanceScaling",
            "getDistortionEffectScale" to "distortionEffectScale",
            "getFovEffectScale" to "fovEffectScale",
            "getBiomeBlendRadius" to "biomeBlendRadius",
            "getCloudRenderMode" to "cloudRenderMode",
            "getGraphicsMode" to "graphicsMode",
            "getAo" to "ao",
            "getChunkBuilderMode" to "chunkBuilderMode",
            "getChatVisibility" to "chatVisibility",
            "getChatOpacity" to "chatOpacity",
            "getChatLineSpacing" to "chatLineSpacing",
            "getTextBackgroundOpacity" to "textBackgroundOpacity",
            "getChatScale" to "chatScale",
            "getChatWidth" to "chatWidth",
            "getChatHeightUnfocused" to "chatHeightUnfocused",
            "getChatHeightFocused" to "chatHeightFocused",
            "getChatDelay" to "chatDelay",
            "getMainArm" to "mainArm",
            "getAttackIndicator" to "attackIndicator",
            "getParticles" to "particles",
            "getNarrator" to "narrator",
            "getMonochromeLogo" to "monochromeLogo",
            "getHideLightningFlashes" to "hideLightningFlashes",
            "getAutoJump" to "autoJump",
            "getAutoSuggestions" to "autoSuggestions",
            "getChatColors" to "chatColors",
            "getChatLinks" to "chatLinks",
            "getChatLinksPrompt" to "chatLinksPrompt",
            "getEnableVsync" to "enableVsync",
            "getEntityShadows" to "entityShadows",
            "getForceUnicodeFont" to "forceUnicodeFont",
            "getInvertYMouse" to "invertYMouse",
            "getDiscreteMouseScroll" to "discreteMouseScroll",
            "getRawMouseInput" to "rawMouseInput",
            "getRealmsNotifications" to "realmsNotifications",
            "getAllowServerListing" to "allowServerListing",
            "getReducedDebugInfo" to "reducedDebugInfo",
            "getShowSubtitles" to "showSubtitles",
            "getBackgroundForChatOnly" to "backgroundForChatOnly",
            "getTouchscreen" to "touchscreen",
            "getFullscreen" to "fullscreen",
            "getBobView" to "bobView",
            "getSneakToggled" to "sneakToggled",
            "getSprintToggled" to "sprintToggled",
            "getHideMatchedNames" to "hideMatchedNames",
            "getShowAutosaveIndicator" to "showAutosaveIndicator",
        )

        /** Vanilla static registry/constant holders checked against target 1.18.2 SDK bytecode. */
        private val SDK_CHECKED_CONSTANT_HOLDERS = setOf(
            "net.minecraft.item.Items",
            "net.minecraft.block.Blocks",
            "net.minecraft.sound.SoundEvents",
            "net.minecraft.entity.EntityType",
            "net.minecraft.world.biome.BiomeKeys",
            "net.minecraft.particle.ParticleTypes",
            "net.minecraft.world.event.GameEvent",
            "net.minecraft.entity.effect.StatusEffects",
            "net.minecraft.enchantment.Enchantments",
        )

        private data class MethodRenameSpec(
            val ownerFqn: String,
            val oldName: String,
            val arity: Int,
            val newName: String,
            val isStatic: Boolean = false,
        )

        private val METHOD_RENAMES = listOf(
            MethodRenameSpec("net.minecraft.entity.Entity", "canHit", 0, "collides"),
            MethodRenameSpec("net.minecraft.entity.Entity", "getHandItems", 0, "getItemsHand"),
            MethodRenameSpec("net.minecraft.entity.Entity", "getDefaultPortalCooldown", 0, "getDefaultNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "hasPortalCooldown", 0, "hasNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "resetPortalCooldown", 0, "resetNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "tickPortal", 0, "tickNetherPortal"),
            MethodRenameSpec("net.minecraft.entity.Entity", "tickPortalCooldown", 0, "tickNetherPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.LivingEntity", "modifyAppliedDamage", 2, "applyEnchantmentsToDamage"),
            MethodRenameSpec("net.minecraft.server.world.ServerWorld", "getStructureTemplateManager", 0, "getStructureManager"),
            MethodRenameSpec("net.minecraft.server.world.ServerWorld", "shouldTickBlockPos", 1, "shouldTick"),
            MethodRenameSpec("net.minecraft.server.network.ServerPlayerEntity", "sendChunkPacket", 2, "sendInitialChunkPackets"),
            MethodRenameSpec("net.minecraft.server.command.CommandManager", "executeWithPrefix", 2, "execute"),
            MethodRenameSpec("net.minecraft.command.argument.ItemPredicateArgumentType", "getItemStackPredicate", 2, "getItemPredicate", isStatic = true),
            MethodRenameSpec("net.minecraft.tag.TagKey", "codec", 1, "identifierCodec", isStatic = true),
            MethodRenameSpec("net.minecraft.tag.TagKey", "unprefixedCodec", 1, "stringCodec", isStatic = true),
        )

        private const val MATH_HELPER_STREAM_BODY = """
private static java.util.stream.IntStream __mpMathHelperStream(int seed, int lowerBound, int upperBound, int steps) {
    if (lowerBound > upperBound) {
        throw new IllegalArgumentException(String.format(java.util.Locale.ROOT, "upperbound %d expected to be > lowerBound %d", upperBound, lowerBound));
    }
    if (steps < 1) {
        throw new IllegalArgumentException(String.format(java.util.Locale.ROOT, "steps expected to be >= 1, was %d", steps));
    }
    if (seed < lowerBound || seed > upperBound) {
        return java.util.stream.IntStream.empty();
    }
    return java.util.stream.IntStream.iterate(seed, i -> {
        int j = Math.abs(seed - i);
        return seed - j >= lowerBound || seed + j <= upperBound;
    }, i -> {
        boolean bl = i <= seed;
        int j = Math.abs(seed - i);
        boolean bl2 = seed + j + steps <= upperBound;
        if (!bl || !bl2) {
            int k = seed - j - (bl ? steps : 0);
            if (k >= lowerBound) {
                return k;
            }
        }
        return seed + j + steps;
    });
}
"""

        /** 1.19.2-only Minecraft & Fabric API types with no lossless 1.18.2 counterpart. */
        internal val NON_LOSSLESS_1192_ONLY_TYPES = mapOf(
            "net.minecraft.entity.mob.WardenEntity" to "WardenEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.entity.passive.AllayEntity" to "AllayEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.entity.passive.FrogEntity" to "FrogEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.entity.passive.TadpoleEntity" to "TadpoleEntity was introduced in 1.19 (Wild Update) and does not exist in 1.18.2.",
            "net.minecraft.block.SculkShriekerBlock" to "SculkShriekerBlock was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.block.SculkCatalystBlock" to "SculkCatalystBlock was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.block.entity.SculkSpreadManager" to "SculkSpreadManager was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.item.GoatHornItem" to "GoatHornItem was introduced in 1.19 and does not exist in 1.18.2.",
            "net.minecraft.network.message.SignedMessage" to "1.19.2 cryptographic signed chat (SignedMessage) does not exist in 1.18.2.",
            "net.minecraft.network.encryption.PlayerPublicKey" to "1.19.2 PlayerPublicKey cryptographic signing does not exist in 1.18.2.",
            "net.minecraft.network.message.MessageSignatureData" to "1.19.2 MessageSignatureData does not exist in 1.18.2.",
            "net.minecraft.network.message.MessageMetadata" to "1.19.2 MessageMetadata does not exist in 1.18.2.",
            "net.minecraft.client.option.SimpleOption" to "1.19.2 SimpleOption codec/widget API has no drop-in 1.18.2 Option equivalent.",
            "net.minecraft.world.gen.structure.Structure" to "1.19.2 Structure codec hierarchy does not map losslessly to 1.18.2 StructureFeature.",
            "net.minecraft.world.gen.structure.StructureType" to "1.19.2 StructureType does not map losslessly to 1.18.2 StructureFeature.",
            "net.minecraft.structure.StructureSet" to "1.19.2 StructureSet API changed incompatibly from 1.18.2.",
            "net.minecraft.world.poi.PointOfInterestTypes" to "1.19.2 PointOfInterestTypes registry class does not exist in 1.18.2 (POI registration changed incompatibly).",
            "net.minecraft.world.event.GameEvent.Emitter" to "1.19.2 GameEvent.Emitter context class does not exist in 1.18.2.",
            "net.minecraft.util.ApiServices" to "1.19.2 ApiServices bundle does not exist in 1.18.2 (replaced separate MinecraftSessionService, GameProfileRepository, UserCache).",
            "net.fabricmc.fabric.api.loot.v2.LootTableEvents" to "Fabric LootTableEvents v2 does not exist in Fabric API 1.18.2; migrate manually to LootTableLoadingCallback v1.",
            "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents" to "Fabric ServerLivingEntityEvents was added after 1.18.2 and does not exist in Fabric API 1.18.2.",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.18.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.guarded(projectDir, name, registeredRuleIds, "fabric.1192.refusal.non-lossless") { executeOwned(projectDir, write) }

    private fun executeOwned(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root, sdk::readEffectiveText)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val pendingWrites = linkedMapOf<Path, String>()

        if (info.mappingMode != Fabric1192ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val hasObjectBuilderDep = info.buildGradleText?.let { buildText ->
            val dsl = Fabric1192GradleDsl.parse(buildText, info.isKotlinDsl)
            val code = dsl.codeTokens
            dsl.projectDependencyBlocks().any { depBlock ->
                dsl.directStatementStartsIn(depBlock).any { s ->
                    val stmt = code.subList(s, dsl.statementEndIdx(s))
                    if (stmt.isEmpty()) return@any false
                    val lead = stmt[0]
                    if (lead.kind == Fabric1192GradleDsl.Kind.IDENT && lead.text in setOf("def", "val", "var")) return@any false
                    stmt.any { tok ->
                        tok.kind == Fabric1192GradleDsl.Kind.STRING && !tok.isMultilineString && (
                            tok.unquoted.contains("net.fabricmc.fabric-api:fabric-api:") ||
                                tok.unquoted == "fabric-object-builder-api-v1"
                            )
                    }
                }
            }
        } ?: false

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSymbolSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(sdk.readEffectiveText(file))
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.1192.refusal.non-lossless", file, 1, "Failed to parse Java source: $msg"))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1192AstResolver.collectProjectTypes(parsed)
        val sdkIdx = sdk.sourceIndex
        val targetIdx = sdk.targetIndex

        val activeClassRenames: Map<String, String> = Fabric1192Mappings.classRenames.filter { (_, target) ->
            targetIdx == null || targetIdx.hasClass(target) || target.startsWith("net.fabricmc.")
        }
        val fileByCu: Map<CompilationUnit, Path> = parsed.entries.associate { (p, c) -> c to p }
        val modifiedFiles = linkedSetOf<Path>()
        val backportedCmdMethods = hashSetOf<MethodDeclaration>()
        val backportedAttrHelpers = hashSetOf<MethodDeclaration>()

        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSymbolSolver,
            )

            fun markOnFile(targetFile: Path, ruleId: String, line: Int, desc: String, before: String, after: String) {
                modifiedFiles.add(targetFile)
                accepted.add(ruleId)
                changes.add(Change(targetFile, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                markOnFile(file, ruleId, line, desc, before, after)
            }

            val emittedRefusalKeys = hashSetOf<String>()
            fun addUniqueRefusal(ruleId: String, line: Int, reason: String) {
                if (emittedRefusalKeys.add("$ruleId:$line:$reason")) {
                    refusals.add(RuleRefusal(ruleId, file, line.coerceAtLeast(1), reason))
                }
            }

            fun typeScopeExpr(anchor: Node, targetFqn: String, wasQualified: Boolean): Expression {
                val simple = targetFqn.substringAfterLast('.')
                val pkg = targetFqn.substringBeforeLast('.')
                val hasImport = cu.imports.any { !it.isStatic && (it.nameAsString == targetFqn || (it.isAsterisk && it.nameAsString == pkg)) }
                val canShorten = !wasQualified && resolver.isSimpleNameSafeAt(anchor, simple, targetFqn, willImportTarget = true, allowVarCollision = false)
                return if (canShorten) {
                    if (!hasImport) ensureImport(cu, targetFqn)
                    NameExpr(simple)
                } else {
                    resolver.buildQualifiedExpr(targetFqn)
                }
            }

            fun classTypeNode(anchor: Node, targetFqn: String, wasQualified: Boolean): ClassOrInterfaceType {
                val simple = targetFqn.substringAfterLast('.')
                val canShorten = !wasQualified && resolver.isSimpleNameSafeAt(anchor, simple, targetFqn, willImportTarget = true, allowVarCollision = true)
                return if (canShorten) {
                    ensureImport(cu, targetFqn)
                    ClassOrInterfaceType(null, simple)
                } else {
                    resolver.buildQualifiedType(targetFqn)
                }
            }

            // -----------------------------------------------------------------
            // Bind the unmodified source call before rewriting nested Text factories.
            val chatOwners = setOf("net.minecraft.entity.Entity", "net.minecraft.entity.player.PlayerEntity",
                "net.minecraft.server.command.CommandOutput", "net.minecraft.server.MinecraftServer",
                "net.minecraft.server.network.ServerPlayerEntity", "net.minecraft.server.command.ServerCommandSource")
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "sendMessage" || call.arguments.size !in 1..2) continue
                val line = call.begin.map { it.line }.orElse(1)
                val scope = call.scope.orElse(null)
                val receiver = if (scope == null) {
                    call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
                } else {
                    runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                        ?: resolver.resolveExprType(scope, sdkIdx)
                }
                val method = runCatching { call.resolve() }.getOrNull()
                val resolvedOwner = runCatching { method?.declaringType()?.qualifiedName }.getOrNull()
                if (resolvedOwner != null && resolvedOwner !in chatOwners) continue // user or unrelated API
                fun refuseChat(detail: String) = addUniqueRefusal("fabric.1192.chat.send-message", line,
                    "[NON_LOSSLESS_FEATURE] sendMessage: $detail")
                if (receiver == null || sdkIdx == null || targetIdx == null) {
                    refuseChat("unresolved receiver, declaration or SDK pair")
                    continue
                }
                val overlay = call.arguments.size == 2
                val sourceDescriptor = if (overlay) "(Lnet/minecraft/text/Text;Z)V" else "(Lnet/minecraft/text/Text;)V"
                val owner: String?
                val selected: Boolean
                if (method != null && resolvedOwner != null) {
                    owner = resolvedOwner
                    selected = runCatching {
                        !method.isStatic && method.returnType.isVoid && method.numberOfParams == call.arguments.size &&
                            method.getParam(0).type.describe() == "net.minecraft.text.Text" &&
                            (!overlay || method.getParam(1).type.describe() == "boolean")
                    }.getOrDefault(false)
                } else {
                    // JavaParser symbol solver can fail to infer generic lambda parameter types (e.g. List<ServerPlayerEntity>.forEach);
                    // prove receiver hierarchy, exact source SDK descriptor, and argument types fail-closed.
                    val receiverHierarchy = resolver.expandHierarchy(receiver, sdkIdx)
                    val projectShadow = receiverHierarchy.mapNotNull { allTypes[it] as? ClassOrInterfaceDeclaration }
                        .any { cls -> cls.methods.any { it.nameAsString == "sendMessage" && it.parameters.size == call.arguments.size } }
                    if (projectShadow) continue
                    val arg0Type = resolver.resolveExprType(call.arguments[0], sdkIdx)
                    val arg1Ok = !overlay || call.arguments[1] is BooleanLiteralExpr ||
                        resolver.resolveExprType(call.arguments[1], sdkIdx) in setOf("boolean", "java.lang.Boolean")
                    val candidateOwners = receiverHierarchy.filter {
                        it in chatOwners && it !in allTypes && sdkIdx.publicInstanceMethod(it, "sendMessage", sourceDescriptor)
                    }
                    owner = candidateOwners.firstOrNull()
                    selected = owner != null &&
                        arg0Type != null && resolver.isSubtypeOf(arg0Type, "net.minecraft.text.Text", sdkIdx) &&
                        arg1Ok
                }
                if (owner == null) {
                    refuseChat("unresolved receiver, declaration or SDK pair")
                    continue
                }
                if (!selected || owner in allTypes || !sdkIdx.publicInstanceMethod(owner, "sendMessage", sourceDescriptor)) {
                    refuseChat("unproved source descriptor")
                    continue
                }
                if (overlay && owner == "net.minecraft.entity.player.PlayerEntity" &&
                    targetIdx.publicInstanceMethod(owner, "sendMessage", sourceDescriptor)
                ) {
                    // PlayerEntity#sendMessage(Text, boolean) exists with identical descriptor in both 1.19.2 and 1.18.2 SDKs.
                    continue
                }
                val feedback = owner == "net.minecraft.server.command.ServerCommandSource"
                val targetOwner = if (overlay) "net.minecraft.server.network.ServerPlayerEntity" else owner
                val (targetName, targetDescriptor) = when {
                    overlay -> "sendMessage" to "(Lnet/minecraft/text/Text;Lnet/minecraft/network/MessageType;Ljava/util/UUID;)V"
                    feedback -> "sendFeedback" to "(Lnet/minecraft/text/Text;Z)V"
                    else -> "sendSystemMessage" to "(Lnet/minecraft/text/Text;Ljava/util/UUID;)V"
                }
                val projectReceiver = allTypes[receiver] as? ClassOrInterfaceDeclaration
                val projectOwners = if (projectReceiver == null) emptyList() else
                    listOf(projectReceiver) + resolver.collectHierarchyFqns(projectReceiver, sdkIdx)
                        .mapNotNull { allTypes[it] as? ClassOrInterfaceDeclaration }
                val targetArity = if (overlay) 3 else 2
                if (projectOwners.any { cls -> cls.methods.any { it.nameAsString == targetName && it.parameters.size == targetArity } } ||
                    !resolver.isSubtypeOf(receiver, targetOwner, sdkIdx) ||
                    !targetIdx.publicInstanceMethod(targetOwner, targetName, targetDescriptor)) {
                    refuseChat("missing exact target method or incompatible receiver")
                    continue
                }
                val before = call.toString()
                if (overlay) {
                    val flag = call.arguments[1] as? BooleanLiteralExpr
                    if (flag == null) {
                        refuseChat("dynamic boolean requires an explicit MessageType mapping")
                        continue
                    }
                    val type = typeScopeExpr(call, "net.minecraft.network.MessageType", false)
                    call.arguments[1] = FieldAccessExpr(type, if (flag.value) "GAME_INFO" else "SYSTEM")
                }
                call.setName(targetName)
                if (feedback) call.addArgument(BooleanLiteralExpr(false))
                else call.addArgument(FieldAccessExpr(typeScopeExpr(call, "net.minecraft.util.Util", false), "NIL_UUID"))
                mark("fabric.1192.chat.send-message", line, "Backport $owner#sendMessage$sourceDescriptor", before, call.toString())
            }

            // 0. Strip dummy @Mixin PlayerEntity/AbstractClientPlayerEntity/ServerPlayerEntity super-only PlayerPublicKey ctors
            //    BEFORE non-lossless type scan so genuine cryptographic PlayerPublicKey uses still fail closed.
            // -----------------------------------------------------------------
            var strippedMixinPublicKey = false
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val isMixin = cls.annotations.any { ann ->
                    resolver.resolveUnqualifiedType(ann.nameAsString, ann)?.replace('$', '.') == "org.spongepowered.asm.mixin.Mixin" ||
                        ann.nameAsString == "Mixin" || ann.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                }
                if (!isMixin) continue
                val directSupers = cls.extendedTypes.mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                val playerExpectedArity = when {
                    "net.minecraft.entity.player.PlayerEntity" in directSupers -> 5
                    "net.minecraft.client.network.AbstractClientPlayerEntity" in directSupers -> 3
                    "net.minecraft.server.network.ServerPlayerEntity" in directSupers -> 4
                    else -> null
                } ?: continue
                for (ctor in cls.constructors) {
                    if (ctor.parameters.size != playerExpectedArity) continue
                    val lastParam = ctor.parameters.last()
                    val lastParamFqn = resolver.resolveTypeFqn(lastParam.type)?.replace('$', '.')
                    if (lastParamFqn != "net.minecraft.network.encryption.PlayerPublicKey") continue
                    if (ctor.body.statements.size != 1) continue
                    val superCall = ctor.body.statements[0] as? ExplicitConstructorInvocationStmt ?: continue
                    if (superCall.isThis || superCall.arguments.size != playerExpectedArity) continue
                    val lastArg = superCall.arguments.last() as? NameExpr ?: continue
                    if (lastArg.nameAsString != lastParam.nameAsString) continue
                    val before = "${ctor.declarationAsString} { $superCall }"
                    ctor.parameters.removeLast()
                    superCall.arguments.removeLast()
                    strippedMixinPublicKey = true
                    mark(
                        "fabric.1192.player.public-key-ctor",
                        ctor.begin.map { it.line }.orElse(1),
                        "Drop dummy @Mixin super-only PlayerPublicKey constructor parameter for 1.18.2",
                        before,
                        "${ctor.declarationAsString} { $superCall }",
                    )
                }
            }
            if (strippedMixinPublicKey) {
                val stillUsesPpk = cu.findAll(ClassOrInterfaceType::class.java).any {
                    resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.network.encryption.PlayerPublicKey"
                }
                if (!stillUsesPpk) {
                    cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.network.encryption.PlayerPublicKey" }
                        .toList().forEach { it.remove() }
                }
            }

            // -----------------------------------------------------------------
            // 0b. Backport @Mixin(IntegratedServer.class) @Inject(method = "<init>") dropping unused 1.19.2 ApiServices
            //     BEFORE Section 1 non-lossless scan so genuine ApiServices uses still fail closed.
            // -----------------------------------------------------------------
            var strippedIntegratedServerApiServices = false
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val targetsIntegratedServer = cls.annotations.any { ann ->
                    val an = ann.nameAsString
                    if (an != "Mixin" && an != "org.spongepowered.asm.mixin.Mixin") return@any false
                    val ce = when (ann) {
                        is SingleMemberAnnotationExpr -> ann.memberValue as? ClassExpr
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                        else -> null
                    }
                    ce != null && resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.server.integrated.IntegratedServer"
                }
                if (!targetsIntegratedServer) continue
                if (targetIdx != null && targetIdx.findConstructorsByArity("net.minecraft.server.integrated.IntegratedServer", 9).isEmpty()) continue
                for (md in cls.methods) {
                    val hookAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                        it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                    } ?: continue
                    val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                    val methodRaw = extractConstString(methodPair.value) ?: continue
                    if (methodRaw != "<init>") continue
                    val params = md.parameters
                    if (params.size != 8) continue
                    val t0 = resolver.resolveTypeFqn(params[0].type)?.replace('$', '.')
                    val t1 = resolver.resolveTypeFqn(params[1].type)?.replace('$', '.')
                    val t2 = resolver.resolveTypeFqn(params[2].type)?.replace('$', '.')
                    val t3 = resolver.resolveTypeFqn(params[3].type)?.replace('$', '.')
                    val t4 = resolver.resolveTypeFqn(params[4].type)?.replace('$', '.')
                    val t5 = resolver.resolveTypeFqn(params[5].type)?.replace('$', '.')
                    val t6 = resolver.resolveTypeFqn(params[6].type)?.replace('$', '.')
                    val t7 = resolver.resolveTypeFqn(params[7].type)?.replace('$', '.')
                    if (t0 != "java.lang.Thread" ||
                        t1 != "net.minecraft.client.MinecraftClient" ||
                        t2 != "net.minecraft.world.level.storage.LevelStorage.Session" ||
                        t3 != "net.minecraft.resource.ResourcePackManager" ||
                        t4 != "net.minecraft.server.SaveLoader" ||
                        t5 != "net.minecraft.util.ApiServices" ||
                        t6 != "net.minecraft.server.WorldGenerationProgressListenerFactory" ||
                        t7?.endsWith("CallbackInfo") != true
                    ) continue
                    val line = md.begin.map { it.line }.orElse(1)
                    val apiParamName = params[5].nameAsString
                    val body = md.body.orElse(null)
                    val usesApiServices = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == apiParamName } == true
                    if (usesApiServices) {
                        addUniqueRefusal(
                            "fabric.1192.mixin.integrated-server-init",
                            line,
                            "[NON_LOSSLESS_FEATURE] @Inject on IntegratedServer#<init> uses 1.19.2 ApiServices parameter '$apiParamName' unavailable in 1.18.2."
                        )
                    } else {
                        val before = md.declarationAsString
                        val sessType = classTypeNode(md, "com.mojang.authlib.minecraft.MinecraftSessionService", false)
                        val repoType = classTypeNode(md, "com.mojang.authlib.GameProfileRepository", false)
                        val cacheType = classTypeNode(md, "net.minecraft.util.UserCache", false)
                        params.removeAt(5)
                        params.add(5, Parameter(cacheType, "__mpUserCache"))
                        params.add(5, Parameter(repoType, "__mpProfileRepo"))
                        params.add(5, Parameter(sessType, "__mpSessionService"))
                        strippedIntegratedServerApiServices = true
                        mark(
                            "fabric.1192.mixin.integrated-server-init",
                            line,
                            "Backport @Inject on IntegratedServer#<init> replacing unused ApiServices with 1.18.2 (MinecraftSessionService, GameProfileRepository, UserCache)",
                            before,
                            md.declarationAsString,
                        )
                    }
                }
            }
            if (strippedIntegratedServerApiServices) {
                val stillUsesApi = cu.findAll(ClassOrInterfaceType::class.java).any {
                    resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.util.ApiServices"
                }
                if (!stillUsesApi) {
                    cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.util.ApiServices" }
                        .toList().forEach { it.remove() }
                }
            }

            // -----------------------------------------------------------------
            // 1. Fail-closed refusals for 1.19.2-only types & custom TextContent implementations
            // -----------------------------------------------------------------
            for (imp in cu.imports) {
                val impLine = imp.begin.map { it.line }.orElse(1)
                if (imp.nameAsString == "net.minecraft.registry" || imp.nameAsString.startsWith("net.minecraft.registry.")) {
                    addUniqueRefusal(
                        "fabric.1192.refusal.non-lossless",
                        impLine,
                        "[UNSUPPORTED_LOADER_API] Package '${imp.nameAsString}' was introduced in Minecraft 1.19.3 and is not a valid Fabric 1.19.2 input."
                    )
                    continue
                }
                if (!imp.isStatic && !imp.isAsterisk) {
                    NON_LOSSLESS_1192_ONLY_TYPES[imp.nameAsString]?.let { msg ->
                        addUniqueRefusal("fabric.1192.refusal.non-lossless", impLine, "[NON_LOSSLESS_FEATURE] ${imp.nameAsString}: $msg")
                    }
                } else if (imp.isStatic) {
                    val candidates = if (imp.isAsterisk) {
                        listOf(imp.nameAsString)
                    } else {
                        listOf(imp.nameAsString, imp.nameAsString.substringBeforeLast('.', ""))
                    }
                    for (cand in candidates) {
                        NON_LOSSLESS_1192_ONLY_TYPES[cand]?.let { msg ->
                            addUniqueRefusal("fabric.1192.refusal.non-lossless", impLine, "[NON_LOSSLESS_FEATURE] $cand: $msg")
                        }
                    }
                }
            }
            for (cit in cu.findAll(ClassOrInterfaceType::class.java)) {
                val p = cit.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === cit) continue
                val fqn = resolver.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
                if (fqn.startsWith("net.minecraft.registry.")) {
                    addUniqueRefusal(
                        "fabric.1192.refusal.non-lossless",
                        cit.begin.map { it.line }.orElse(1),
                        "[UNSUPPORTED_LOADER_API] Type '$fqn' belongs to Minecraft 1.19.3+ package 'net.minecraft.registry' and is not a valid Fabric 1.19.2 input."
                    )
                    continue
                }
                NON_LOSSLESS_1192_ONLY_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1192.refusal.non-lossless", cit.begin.map { it.line }.orElse(1), "[NON_LOSSLESS_FEATURE] $fqn: $msg")
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val faLine = fa.begin.map { it.line }.orElse(1)
                for (expr in listOf(fa.scope, fa)) {
                    val fqn = resolver.resolveStaticTypeExpr(expr)?.replace('$', '.') ?: continue
                    NON_LOSSLESS_1192_ONLY_TYPES[fqn]?.let { msg ->
                        addUniqueRefusal("fabric.1192.refusal.non-lossless", faLine, "[NON_LOSSLESS_FEATURE] $fqn: $msg")
                    }
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val sc = mc.scope.orElse(null) ?: continue
                val fqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                NON_LOSSLESS_1192_ONLY_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1192.refusal.non-lossless", mc.begin.map { it.line }.orElse(1), "[NON_LOSSLESS_FEATURE] $fqn: $msg")
                }
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (impl in cls.implementedTypes) {
                    val fqn = resolver.resolveTypeFqn(impl)?.replace('$', '.') ?: continue
                    if (fqn == "net.minecraft.text.TextContent") {
                        addUniqueRefusal(
                            "fabric.1192.refusal.non-lossless",
                            impl.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Custom TextContent implementation '${cls.nameAsString}' has no 1.18.2 TextContent interface equivalent."
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // 2. Text 1.19.2 static factories -> 1.18.2 constructors (Text.literal/translatable/empty/keybind/selector/score/nbt)
            //    Post-order traversal ensures nested calls like Text.translatable("a", Text.translatable("b"))
            //    rewrite inner arguments before cloning them into the outer constructor.
            // -----------------------------------------------------------------
            for (mc in cu.findAll(MethodCallExpr::class.java, Node.TreeTraversal.POSTORDER).toList()) {
                if (mc.parentNode.isEmpty) continue
                val sc = mc.scope.orElse(null) ?: continue
                val line = mc.begin.map { it.line }.orElse(1)
                val staticScope = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                if (staticScope == "net.minecraft.text.Text") {
                    if (mc.nameAsString == "empty" && mc.arguments.isEmpty()) {
                        val before = mc.toString()
                        val litType = classTypeNode(mc, "net.minecraft.text.LiteralText", sc is FieldAccessExpr)
                        val ctor = ObjectCreationExpr(null, litType, NodeList(StringLiteralExpr("")))
                        mc.replace(ctor)
                        mark("fabric.1192.text.empty", line, "Backport Text.empty() to fresh mutable new LiteralText(\"\")", before, ctor.toString())
                        continue
                    }
                    val ctorFqn = TEXT_FACTORY_TO_CTOR[mc.nameAsString]
                    if (ctorFqn != null) {
                        val before = mc.toString()
                        val ctorType = classTypeNode(mc, ctorFqn, sc is FieldAccessExpr)
                        val ctor = ObjectCreationExpr(null, ctorType, NodeList(mc.arguments.map { it.clone() }))
                        mc.replace(ctor)
                        mark("fabric.1192.text.factory-to-ctor", line, "Backport Text.${mc.nameAsString}(...) to new ${ctorFqn.substringAfterLast('.')}(...)", before, ctor.toString())
                        continue
                    }
                    if (mc.nameAsString == "nbt" && mc.arguments.size == 4) {
                        val dsArg = mc.arguments[3] as? ObjectCreationExpr
                        val dsFqn = dsArg?.let { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                        val targetNbtFqn = dsFqn?.let { NBT_DATA_SOURCE_TO_TEXT[it] }
                        if (targetNbtFqn != null && dsArg.arguments.size == 1 && dsArg.anonymousClassBody.isEmpty) {
                            val before = mc.toString()
                            val nbtScope = classTypeNode(mc, "net.minecraft.text.NbtText", false)
                            val subType = ClassOrInterfaceType(nbtScope, targetNbtFqn.substringAfterLast('.'))
                            val ctor = ObjectCreationExpr(
                                null,
                                subType,
                                NodeList(
                                    mc.arguments[0].clone(),
                                    mc.arguments[1].clone(),
                                    dsArg.arguments[0].clone(),
                                    mc.arguments[2].clone(),
                                )
                            )
                            mc.replace(ctor)
                            mark("fabric.1192.text.factory-to-ctor", line, "Backport Text.nbt(...) to new NbtText.${targetNbtFqn.substringAfterLast('.')}(...)", before, ctor.toString())
                            // Clean up unused 1.19.2 NbtDataSource import if no longer referenced
                            if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == dsFqn.substringAfterLast('.') }) {
                                cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == dsFqn }
                                    .toList().forEach { it.remove() }
                            }
                        } else {
                            addUniqueRefusal("fabric.1192.text.factory-to-ctor", line, "[NON_LOSSLESS_FEATURE] Text.nbt(...) with non-literal NbtDataSource '$mc' cannot be statically mapped to a 1.18.2 NbtText subclass.")
                        }
                        continue
                    }
                }
                // Text#copyContentOnly() -> Text#shallowCopy()
                if (mc.nameAsString == "copyContentOnly" && mc.arguments.isEmpty()) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.text.Text", sdkIdx)) {
                        val before = mc.toString()
                        mc.setName("shallowCopy")
                        mark("fabric.1192.text.copy-content-only", line, "Backport Text#copyContentOnly() to Text#shallowCopy()", before, mc.toString())
                    }
                }
            }
            // Text::literal / Text::translatable / Text::empty method references -> LiteralText::new etc.
            for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                if (mref.parentNode.isEmpty) continue
                val staticScope = resolver.resolveStaticTypeExpr(mref.scope)?.replace('$', '.') ?: continue
                if (staticScope != "net.minecraft.text.Text") continue
                val line = mref.begin.map { it.line }.orElse(1)
                val wasQualified = mref.scope is TypeExpr && (mref.scope as TypeExpr).type is ClassOrInterfaceType &&
                    ((mref.scope as TypeExpr).type as ClassOrInterfaceType).scope.isPresent
                if (mref.identifier == "empty") {
                    val before = mref.toString()
                    val litType = classTypeNode(mref, "net.minecraft.text.LiteralText", wasQualified)
                    val lambda = LambdaExpr(NodeList(), ExpressionStmt(ObjectCreationExpr(null, litType, NodeList(StringLiteralExpr("")))), true)
                    mref.replace(lambda)
                    mark("fabric.1192.text.empty", line, "Backport Text::empty method reference to () -> new LiteralText(\"\")", before, lambda.toString())
                    continue
                }
                val ctorFqn = TEXT_FACTORY_TO_CTOR[mref.identifier] ?: continue
                val before = mref.toString()
                val ctorType = classTypeNode(mref, ctorFqn, wasQualified)
                val replacement = MethodReferenceExpr(TypeExpr(ctorType), NodeList(), "new")
                mref.replace(replacement)
                mark("fabric.1192.text.factory-to-ctor", line, "Backport Text::${mref.identifier} method reference to ${ctorFqn.substringAfterLast('.')}::new", before, replacement.toString())
            }

            // -----------------------------------------------------------------
            // 3. net.minecraft.util.math.random.Random -> java.util.Random (factories, imports, types, Mixin @At)
            //    + Mixin non-public target inner class -> @Mixin(targets = "pkg.Outer$Inner")
            // -----------------------------------------------------------------
            if (targetIdx != null) {
                val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (ann in cu.findAll(SingleMemberAnnotationExpr::class.java).toList()) {
                    val annName = ann.nameAsString
                    if (annName != "Mixin" && annName != "org.spongepowered.asm.mixin.Mixin") continue
                    val ce = ann.memberValue as? ClassExpr ?: continue
                    val fqn = resolver.resolveTypeFqn(ce.type)?.replace('$', '.') ?: continue
                    val ct = targetIdx.getClass(fqn) ?: continue
                    if (!targetIdx.isPublicClass(ct.name) && ct.name.substringBeforeLast('.', "") != pkgName) {
                        val before = ann.toString()
                        val replacement = NormalAnnotationExpr(
                            ann.name.clone(),
                            NodeList(MemberValuePair("targets", StringLiteralExpr(ct.name)))
                        )
                        ann.replace(replacement)
                        mark(
                            "fabric.1192.mixin.private-inner-target",
                            ann.begin.map { it.line }.orElse(1),
                            "Rewrite non-public 1.18.2 @Mixin target class ${ct.name} to string targets",
                            before,
                            replacement.toString(),
                        )
                    }
                }
                for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                    val annName = ann.nameAsString
                    if (annName == "At" || annName == "org.spongepowered.asm.mixin.injection.At") {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString != "target") continue
                            val raw = extractConstString(pair.value) ?: continue
                            if (MC_RANDOM_DESC !in raw) continue
                            val m = MIXIN_TARGET_RX.matchEntire(raw) ?: continue
                            val ownerBin = m.groupValues[1].replace('/', '.')
                            val methodName = m.groupValues[2]
                            val desc = m.groupValues[3]
                            if (targetIdx.hasMethod(ownerBin, methodName, desc)) continue
                            val newDesc = desc.replace(MC_RANDOM_DESC, JAVA_RANDOM_DESC)
                            if (!targetIdx.hasMethod(ownerBin, methodName, newDesc)) continue
                            val updated = "L${m.groupValues[1]};$methodName$newDesc"
                            pair.setValue(StringLiteralExpr(updated))
                            mark("fabric.1192.random.mixin-target", pair.begin.map { it.line }.orElse(1), "Backport Mixin @At target descriptor MC Random -> java.util.Random", raw, updated)
                        }
                    } else if (annName in MIXIN_HOOK_ANN_NAMES) {
                        val enclosingCls = ann.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val mixinTargetOwner = enclosingCls?.annotations?.firstNotNullOfOrNull { ma ->
                            if (ma.nameAsString != "Mixin" && ma.nameAsString != "org.spongepowered.asm.mixin.Mixin") return@firstNotNullOfOrNull null
                            val ce = when (ma) {
                                is SingleMemberAnnotationExpr -> ma.memberValue as? ClassExpr
                                is NormalAnnotationExpr -> ma.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                                else -> null
                            }
                            ce?.let { resolver.resolveTypeFqn(it.type)?.replace('$', '.') }
                        }
                        for (pair in ann.pairs) {
                            if (pair.nameAsString != "method") continue
                            val exprs: List<Expression> = when (val v = pair.value) {
                                is ArrayInitializerExpr -> v.values.toList()
                                else -> listOf(v)
                            }
                            for (expr in exprs) {
                                val raw = extractConstString(expr) ?: continue
                                if (MC_RANDOM_DESC !in raw) continue
                                val m = MIXIN_METHOD_DESC_RX.matchEntire(raw) ?: continue
                                val explicitOwnerSlash = m.groupValues[1]
                                val ownerBin = if (explicitOwnerSlash.isNotEmpty()) explicitOwnerSlash.replace('/', '.') else (mixinTargetOwner ?: continue)
                                val methodName = m.groupValues[2]
                                val desc = m.groupValues[3]
                                if (targetIdx.hasMethod(ownerBin, methodName, desc)) continue
                                val newDesc = desc.replace(MC_RANDOM_DESC, JAVA_RANDOM_DESC)
                                if (!targetIdx.hasMethod(ownerBin, methodName, newDesc)) continue
                                val prefix = if (explicitOwnerSlash.isNotEmpty()) "L$explicitOwnerSlash;" else ""
                                val updated = "$prefix$methodName$newDesc"
                                expr.replace(StringLiteralExpr(updated))
                                mark("fabric.1192.random.mixin-target", expr.begin.map { it.line }.orElse(1), "Backport Mixin @$annName method descriptor MC Random -> java.util.Random", raw, updated)
                            }
                        }
                    }
                }
            }

            val hadMcRandomImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MC_RANDOM }
            val hadJavaRandomImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == JAVA_RANDOM }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != MC_RANDOM) continue
                val line = mc.begin.map { it.line }.orElse(1)
                when {
                    mc.nameAsString in setOf("create", "createLocal", "createThreadSafe") && mc.arguments.size <= 1 -> {
                        val before = mc.toString()
                        val randType = if (hadMcRandomImport || hadJavaRandomImport) {
                            ClassOrInterfaceType(null, "Random")
                        } else {
                            resolver.buildQualifiedType(JAVA_RANDOM)
                        }
                        val ctor = ObjectCreationExpr(null, randType, NodeList(mc.arguments.map { it.clone() }))
                        mc.replace(ctor)
                        mark("fabric.1192.random.mc-to-java", line, "Backport $MC_RANDOM.${mc.nameAsString}(...) to new java.util.Random(...)", before, ctor.toString())
                    }
                    else -> {
                        addUniqueRefusal("fabric.1192.random.mc-to-java", line, "[NON_LOSSLESS_FEATURE] Unsupported 1.19.2 $MC_RANDOM static factory '$mc' has no 1.18.2 java.util.Random equivalent.")
                    }
                }
            }
            if (hadMcRandomImport) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == MC_RANDOM) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        if (hadJavaRandomImport) {
                            imp.remove()
                        } else {
                            imp.setName(JAVA_RANDOM)
                        }
                        mark("fabric.1192.random.mc-to-java", line, "Backport import $MC_RANDOM -> $JAVA_RANDOM", MC_RANDOM, JAVA_RANDOM)
                    }
                }
            }
            // Explicitly qualified net.minecraft.util.math.random.Random type references -> java.util.Random
            for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (cit.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
                if (fqn != MC_RANDOM) continue
                val replacement = resolver.buildQualifiedType(JAVA_RANDOM)
                cit.typeArguments.ifPresent { replacement.setTypeArguments(it) }
                cit.replace(replacement)
                mark("fabric.1192.random.mc-to-java", cit.begin.map { it.line }.orElse(1), "Backport qualified type $MC_RANDOM -> $JAVA_RANDOM", MC_RANDOM, JAVA_RANDOM)
            }

            // -----------------------------------------------------------------
            // 4. PlayerEntity/World constructors (drop trailing null PlayerPublicKey; Mixin World 8->7 super)
            // -----------------------------------------------------------------
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val directSupers = cls.extendedTypes.mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                val playerExpectedArity = when {
                    "net.minecraft.entity.player.PlayerEntity" in directSupers -> 5
                    "net.minecraft.client.network.AbstractClientPlayerEntity" in directSupers -> 3
                    "net.minecraft.server.network.ServerPlayerEntity" in directSupers -> 4
                    else -> null
                }
                if (playerExpectedArity != null) {
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (superCall.isThis || superCall.arguments.size != playerExpectedArity) continue
                        val lastArg = superCall.arguments.last()
                        val line = superCall.begin.map { it.line }.orElse(1)
                        if (lastArg is NullLiteralExpr) {
                            val before = superCall.toString()
                            superCall.arguments.removeLast()
                            mark("fabric.1192.player.public-key-ctor", line, "Drop trailing null PlayerPublicKey argument from super constructor", before, superCall.toString())
                        } else {
                            addUniqueRefusal("fabric.1192.player.public-key-ctor", line, "[NON_LOSSLESS_FEATURE] Non-null PlayerPublicKey argument '$lastArg' cannot be backported to 1.18.2.")
                        }
                    }
                }
                if ("net.minecraft.world.World" in directSupers) {
                    val isMixin = cls.annotations.any { ann ->
                        resolver.resolveQualifiedTypeFqn(ann.nameAsString, ann) == "org.spongepowered.asm.mixin.Mixin" ||
                            ann.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                    }
                    val world = "net.minecraft.world.World"
                    val expected = listOf("net.minecraft.world.MutableWorldProperties", "net.minecraft.util.registry.RegistryKey",
                        "net.minecraft.util.registry.RegistryEntry", "java.util.function.Supplier", "boolean", "boolean", "long", "int")
                    val descriptor = listOf("Lnet/minecraft/world/MutableWorldProperties;", "Lnet/minecraft/util/registry/RegistryKey;",
                        "Lnet/minecraft/util/registry/RegistryEntry;", "Ljava/util/function/Supplier;", "Z", "Z", "J", "I")
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (superCall.isThis || superCall.arguments.size != 8) continue
                        val line = superCall.begin.map { it.line }.orElse(1)
                        val last = superCall.arguments[7] as? NameExpr
                        val forwarded = ctor.parameters.size >= 8 && expected.indices.all { index ->
                            val parameter = ctor.parameters[index]
                            !parameter.isVarArgs && resolver.resolveTypeFqn(parameter.type) == expected[index] &&
                                (superCall.arguments[index] as? NameExpr)?.nameAsString == parameter.nameAsString
                        }
                        val proven = isMixin && world !in allTypes && forwarded && last != null &&
                            ctor.body.findAll(NameExpr::class.java).none { it !== last && it.nameAsString == last.nameAsString } &&
                            sdkIdx?.accessibleConstructor(world, descriptor) == true &&
                            targetIdx?.accessibleConstructor(world, descriptor.dropLast(1)) == true &&
                            cls.constructors.none { other -> other !== ctor && other.parameters.size == ctor.parameters.size - 1 }
                        if (!proven) {
                            addUniqueRefusal("fabric.1192.world.mixin-super-ctor", line,
                                "[NON_LOSSLESS_FEATURE] Unproved World constructor signature or non-discardable maxChainedNeighborUpdates.")
                            continue
                        }
                        val before = superCall.toString()
                        superCall.arguments.removeAt(7)
                        ctor.parameters.removeAt(7)
                        mark("fabric.1192.world.mixin-super-ctor", line, "Remove forwarded Mixin World limit", before, superCall.toString())
                    }
                }
                if ("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagProvider" in directSupers) {
                    val needs3Arg = targetIdx == null || (
                        targetIdx.findConstructorsByArity("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagProvider", 3).isNotEmpty() &&
                            targetIdx.findConstructorsByArity("net.fabricmc.fabric.api.datagen.v1.provider.FabricTagProvider", 2).isEmpty()
                        )
                    if (needs3Arg) {
                        for (ctor in cls.constructors) {
                            val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                            if (superCall.isThis || superCall.arguments.size != 2) continue
                            val line = superCall.begin.map { it.line }.orElse(1)
                            val regArg = superCall.arguments[1] as? FieldAccessExpr
                            val regOwner = regArg?.let { resolver.resolveStaticTypeExpr(it.scope)?.replace('$', '.') }
                            val tagPath = if (regOwner == "net.minecraft.util.registry.Registry") FABRIC_TAG_PROVIDER_PATHS[regArg.nameAsString] else null
                            if (tagPath != null) {
                                val before = superCall.toString()
                                superCall.arguments.add(StringLiteralExpr(tagPath))
                                mark("fabric.1192.fapi.datagen-tag-provider", line, "Backport 2-arg FabricTagProvider super(...) to 1.18.2 3-arg super(..., \"$tagPath\")", before, superCall.toString())
                            } else {
                                addUniqueRefusal("fabric.1192.fapi.datagen-tag-provider", line, "[NON_LOSSLESS_FEATURE] FabricTagProvider 2-arg super(...) with '${superCall.arguments[1]}' cannot be statically mapped to a 1.18.2 tag path.")
                            }
                        }
                    }
                }
            }
            val currentPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                if (fqn in PROTECTED_TOOL_CTORS && oce.arguments.size == 4 && oce.anonymousClassBody.isEmpty && currentPkg != "net.minecraft.item") {
                    if (targetIdx == null || targetIdx.hasProtectedConstructor(fqn, 4)) {
                        val before = oce.toString()
                        oce.setAnonymousClassBody(NodeList())
                        mark("fabric.1192.tool.protected-ctor", oce.begin.map { it.line }.orElse(1), "Wrap protected 1.18.2 ${fqn.substringAfterLast('.')} constructor in anonymous subclass", before, oce.toString())
                    }
                    continue
                }
                val expectedArity = when (fqn) {
                    "net.minecraft.server.network.ServerPlayerEntity" -> 4
                    "net.minecraft.client.network.AbstractClientPlayerEntity" -> 3
                    "net.minecraft.entity.player.PlayerEntity" -> 5
                    else -> null
                } ?: continue
                if (oce.arguments.size == expectedArity) {
                    val lastArg = oce.arguments.last()
                    val line = oce.begin.map { it.line }.orElse(1)
                    if (lastArg is NullLiteralExpr) {
                        val before = oce.toString()
                        oce.arguments.removeLast()
                        mark("fabric.1192.player.public-key-ctor", line, "Drop trailing null PlayerPublicKey from $fqn constructor", before, oce.toString())
                    } else {
                        addUniqueRefusal("fabric.1192.player.public-key-ctor", line, "[NON_LOSSLESS_FEATURE] Non-null PlayerPublicKey '$lastArg' in $fqn constructor has no 1.18.2 equivalent.")
                    }
                }
            }

            // -----------------------------------------------------------------
            // 5. Fabric Command API v2 -> v1 + CommandRegistryAccess argument backport
            // -----------------------------------------------------------------
            var hasCmdV2 = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "register" || mc.arguments.size != 1) continue
                val fa = mc.scope.orElse(null) as? FieldAccessExpr ?: continue
                if (fa.nameAsString != "EVENT") continue
                if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != FAPI_CMD_V2) continue
                hasCmdV2 = true
                val line = mc.begin.map { it.line }.orElse(1)
                var unwrappedArg: Expression = mc.arguments[0]
                while (unwrappedArg is EnclosedExpr) unwrappedArg = unwrappedArg.inner
                val arg0 = unwrappedArg
                if (arg0 is LambdaExpr && arg0.parameters.size == 3) {
                    val accessParam = arg0.parameters[1].nameAsString
                    val envParam = arg0.parameters[2].nameAsString
                    // Backport 1-arg BlockStateArgumentType.blockState(accessParam) etc. inside lambda first
                    for (innerMc in arg0.body.findAll(MethodCallExpr::class.java).toList()) {
                        if (innerMc.arguments.size != 1) continue
                        val isc = innerMc.scope.orElse(null) ?: continue
                        val owner = resolver.resolveStaticTypeExpr(isc)?.replace('$', '.') ?: continue
                        if (COMMAND_REGISTRY_ACCESS_FACTORIES[owner] != innerMc.nameAsString) continue
                        val a0 = innerMc.arguments[0]
                        if (a0 is NameExpr && a0.nameAsString == accessParam) {
                            val beforeArg = innerMc.toString()
                            innerMc.setArguments(NodeList())
                            mark("fabric.1192.command.registry-access-arg", innerMc.begin.map { it.line }.orElse(1), "Drop CommandRegistryAccess argument in ${innerMc.nameAsString}() for 1.18.2", beforeArg, innerMc.toString())
                        }
                    }
                    // Check if registryAccess is still referenced in body
                    val accessStillUsed = arg0.body.findAll(NameExpr::class.java).any { it.nameAsString == accessParam }
                    if (accessStillUsed) {
                        addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] CommandRegistrationCallback v2 lambda uses CommandRegistryAccess '$accessParam' which has no 1.18.2 equivalent.")
                        continue
                    }
                    // Check environment usages: only `envParam.dedicated` is losslessly equivalent to v1 `boolean dedicated`
                    val envRefs = arg0.body.findAll(NameExpr::class.java).filter { it.nameAsString == envParam }
                    val unsupportedEnv = envRefs.any { nr ->
                        val p = nr.parentNode.orElse(null) as? FieldAccessExpr
                        p == null || p.scope !== nr || p.nameAsString != "dedicated"
                    }
                    if (unsupportedEnv) {
                        addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] CommandRegistrationCallback v2 RegistrationEnvironment '$envParam' uses non-dedicated field/method unavailable in v1.")
                        continue
                    }
                    val before = arg0.toString()
                    val dedName = "dedicated"
                    for (nr in envRefs) {
                        val p = nr.parentNode.orElse(null) as? FieldAccessExpr ?: continue
                        p.replace(NameExpr(dedName))
                    }
                    val p0 = arg0.parameters[0].clone()
                    val dedParam = if (p0.type is UnknownType) {
                        Parameter(UnknownType(), dedName)
                    } else {
                        Parameter(PrimitiveType.booleanType(), dedName)
                    }
                    val newParams = NodeList(p0, dedParam)
                    arg0.setParameters(newParams)
                    if (fa.scope is FieldAccessExpr) {
                        fa.setScope(typeScopeExpr(fa, FAPI_CMD_V1, true))
                    }
                    mark("fabric.1192.fapi.command-v2-to-v1", line, "Backport Fabric CommandRegistrationCallback v2 lambda to v1 (dispatcher, dedicated)", before, arg0.toString())
                } else if (arg0 is MethodReferenceExpr) {
                    val refOwnerFqn = resolver.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.')
                    val ownerDecl = refOwnerFqn?.let { allTypes[it] as? ClassOrInterfaceDeclaration }
                    val ownerCu = ownerDecl?.findCompilationUnit()?.orElse(null)
                    val ownerFile = ownerCu?.let { fileByCu[it] }
                    val ownerResolver = ownerCu?.let {
                        if (it === cu) resolver else Fabric1192AstResolver(it, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSymbolSolver)
                    }
                    val matchingMethods = if (ownerDecl != null && ownerResolver != null) {
                        ownerDecl.methods.filter { md ->
                            md.isStatic && md.nameAsString == arg0.identifier && md.body.isPresent && (
                                md in backportedCmdMethods || (
                                    md.parameters.size == 3 &&
                                        ownerResolver.resolveTypeFqn(md.parameters[0].type)?.replace('$', '.') == "com.mojang.brigadier.CommandDispatcher" &&
                                        ownerResolver.resolveTypeFqn(md.parameters[1].type)?.replace('$', '.') == "net.minecraft.command.CommandRegistryAccess" &&
                                        ownerResolver.resolveTypeFqn(md.parameters[2].type)?.replace('$', '.') == "net.minecraft.server.command.CommandManager.RegistrationEnvironment"
                                    )
                                )
                        }
                    } else emptyList()
                    val targetMd = matchingMethods.singleOrNull()
                    if (targetMd != null && ownerFile != null && ownerCu != null && ownerResolver != null) {
                        if (targetMd !in backportedCmdMethods) {
                            val body = targetMd.body.get()
                            val accessParam = targetMd.parameters[1].nameAsString
                            val envParam = targetMd.parameters[2].nameAsString
                            for (innerMc in body.findAll(MethodCallExpr::class.java).toList()) {
                                if (innerMc.arguments.size != 1) continue
                                val isc = innerMc.scope.orElse(null) ?: continue
                                val owner = ownerResolver.resolveStaticTypeExpr(isc)?.replace('$', '.') ?: continue
                                if (COMMAND_REGISTRY_ACCESS_FACTORIES[owner] != innerMc.nameAsString) continue
                                val a0 = innerMc.arguments[0]
                                if (a0 is NameExpr && a0.nameAsString == accessParam) {
                                    val beforeArg = innerMc.toString()
                                    innerMc.setArguments(NodeList())
                                    markOnFile(ownerFile, "fabric.1192.command.registry-access-arg", innerMc.begin.map { it.line }.orElse(1), "Drop CommandRegistryAccess argument in ${innerMc.nameAsString}() for 1.18.2", beforeArg, innerMc.toString())
                                }
                            }
                            val accessStillUsed = body.findAll(NameExpr::class.java).any { it.nameAsString == accessParam }
                            if (accessStillUsed) {
                                addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] CommandRegistrationCallback v2 method reference '$arg0' uses CommandRegistryAccess '$accessParam' which has no 1.18.2 equivalent.")
                                continue
                            }
                            val envRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == envParam }
                            val unsupportedEnv = envRefs.any { nr ->
                                val p = nr.parentNode.orElse(null) as? FieldAccessExpr
                                p == null || p.scope !== nr || p.nameAsString != "dedicated"
                            }
                            if (unsupportedEnv) {
                                addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] CommandRegistrationCallback v2 method reference '$arg0' uses non-dedicated RegistrationEnvironment '$envParam' unavailable in v1.")
                                continue
                            }
                            val beforeMd = targetMd.declarationAsString
                            val dedName = "dedicated"
                            for (nr in envRefs) {
                                val p = nr.parentNode.orElse(null) as? FieldAccessExpr ?: continue
                                p.replace(NameExpr(dedName))
                            }
                            val p0 = targetMd.parameters[0].clone()
                            targetMd.setParameters(NodeList(p0, Parameter(PrimitiveType.booleanType(), dedName)))
                            backportedCmdMethods.add(targetMd)
                            val ownerStillUsesCra = ownerCu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CommandRegistryAccess" }
                            if (!ownerStillUsesCra) {
                                ownerCu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.command.CommandRegistryAccess" }
                                    .toList().forEach { it.remove() }
                            }
                            markOnFile(ownerFile, "fabric.1192.fapi.command-v2-to-v1", targetMd.begin.map { it.line }.orElse(1), "Backport CommandRegistrationCallback v2 target method '${targetMd.nameAsString}' to v1 (dispatcher, boolean dedicated)", beforeMd, targetMd.declarationAsString)
                        }
                        if (fa.scope is FieldAccessExpr) {
                            val beforeScope = fa.toString()
                            fa.setScope(typeScopeExpr(fa, FAPI_CMD_V1, true))
                            mark("fabric.1192.fapi.command-v2-to-v1", line, "Backport Fabric CommandRegistrationCallback v2 method-reference registration to v1", beforeScope, fa.toString())
                        }
                    } else {
                        addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] Non-lambda CommandRegistrationCallback v2 registration '$arg0' requires manual v1 adaptation.")
                    }
                } else {
                    addUniqueRefusal("fabric.1192.fapi.command-v2-to-v1", line, "[NON_LOSSLESS_FEATURE] Non-lambda CommandRegistrationCallback v2 registration '$arg0' requires manual v1 adaptation.")
                }
            }
            if (hasCmdV2 && refusals.none { it.file == file && it.ruleId == "fabric.1192.fapi.command-v2-to-v1" }) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == FAPI_CMD_V2) {
                        imp.setName(FAPI_CMD_V1)
                        mark("fabric.1192.fapi.command-v2-to-v1", imp.begin.map { it.line }.orElse(1), "Backport import CommandRegistrationCallback v2 -> v1", FAPI_CMD_V2, FAPI_CMD_V1)
                    }
                }
                // Remove unused CommandRegistryAccess import if no longer referenced
                val stillUsesCra = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CommandRegistryAccess" }
                if (!stillUsesCra) {
                    cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.command.CommandRegistryAccess" }
                        .toList().forEach { it.remove() }
                }
            }

            // -----------------------------------------------------------------
            // 5b. ResourceManager#findResources(dir, id -> id.getPath()...).entrySet() for-each loops -> 1.18.2 Collection<Identifier>
            // -----------------------------------------------------------------
            for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
                val iterCall = fe.iterable as? MethodCallExpr ?: continue
                if (iterCall.nameAsString != "entrySet" || iterCall.arguments.isNotEmpty()) continue
                val findCall = iterCall.scope.orElse(null) as? MethodCallExpr ?: continue
                if (findCall.nameAsString != "findResources" || findCall.arguments.size != 2) continue
                val mgrExpr = findCall.scope.orElse(null) ?: continue
                if (mgrExpr !is NameExpr && mgrExpr !is FieldAccessExpr && mgrExpr !is ThisExpr) continue
                val mgrType = resolver.resolveExprType(mgrExpr, sdkIdx)?.replace('$', '.')
                if (!resolver.isSubtypeOf(mgrType, "net.minecraft.resource.ResourceManager", sdkIdx)) continue
                val entryVar = fe.variable.variables.singleOrNull() ?: continue
                val entryName = entryVar.nameAsString
                val line = fe.begin.map { it.line }.orElse(1)
                val pred = findCall.arguments[1] as? LambdaExpr
                if (pred == null || pred.parameters.size != 1) {
                    addUniqueRefusal("fabric.1192.resource.manager-api", line, "[NON_LOSSLESS_FEATURE] ResourceManager#findResources predicate '${findCall.arguments[1]}' cannot be statically mapped to 1.18.2 Predicate<String>.")
                    continue
                }
                val predParam = pred.parameters[0].nameAsString
                val predParamRefs = pred.body.findAll(NameExpr::class.java).filter { it.nameAsString == predParam }
                val allGetPath = predParamRefs.isNotEmpty() && predParamRefs.all { nr ->
                    val p = nr.parentNode.orElse(null) as? MethodCallExpr
                    p != null && p.scope.orElse(null) === nr && p.nameAsString == "getPath" && p.arguments.isEmpty()
                }
                if (!allGetPath) {
                    addUniqueRefusal("fabric.1192.resource.manager-api", line, "[NON_LOSSLESS_FEATURE] ResourceManager#findResources predicate uses Identifier beyond getPath(); 1.18.2 only supplies path String.")
                    continue
                }
                val entryRefs = fe.body.findAll(NameExpr::class.java).filter { it.nameAsString == entryName }
                val allKeyOrVal = entryRefs.all { nr ->
                    val p = nr.parentNode.orElse(null) as? MethodCallExpr
                    p != null && p.scope.orElse(null) === nr && p.arguments.isEmpty() && (p.nameAsString == "getKey" || p.nameAsString == "getValue")
                }
                if (!allKeyOrVal) {
                    addUniqueRefusal("fabric.1192.resource.manager-api", line, "[NON_LOSSLESS_FEATURE] Map.Entry '$entryName' from findResources() is used beyond getKey()/getValue().")
                    continue
                }

                val before = fe.iterable.toString()
                val usedNames = fe.body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                val idVarName = if ("__mpResId" !in usedNames) "__mpResId" else "${entryName}Id"
                // Rewrite predicate id -> id.getPath()... to id -> id...
                for (nr in predParamRefs) {
                    val getPathCall = nr.parentNode.orElse(null) as? MethodCallExpr ?: continue
                    getPathCall.replace(NameExpr(predParam))
                }
                // Replace entry.getKey() and entry.getValue() (.getReader() directly if chained!)
                for (nr in entryRefs.toList()) {
                    val call = nr.parentNode.orElse(null) as? MethodCallExpr ?: continue
                    if (call.nameAsString == "getKey") {
                        call.replace(NameExpr(idVarName))
                    } else if (call.nameAsString == "getValue") {
                        val getResCall = MethodCallExpr(mgrExpr.clone(), "getResource", NodeList(NameExpr(idVarName)))
                        val outer = call.parentNode.orElse(null) as? MethodCallExpr
                        if (outer != null && outer.scope.orElse(null) === call && outer.nameAsString == "getReader" && outer.arguments.isEmpty()) {
                            val readerExpr = StaticJavaParser.parseExpression<Expression>(
                                "new java.io.BufferedReader(new java.io.InputStreamReader($getResCall.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))"
                            )
                            outer.replace(readerExpr)
                        } else {
                            call.replace(getResCall)
                        }
                    }
                }
                entryVar.setType(classTypeNode(fe, "net.minecraft.util.Identifier", false))
                entryVar.setName(idVarName)
                fe.setIterable(findCall.clone())
                mark("fabric.1192.resource.manager-api", line, "Backport 1.19.2 ResourceManager#findResources(...).entrySet() loop to 1.18.2 Collection<Identifier>", before, fe.iterable.toString())
            }

            // -----------------------------------------------------------------
            // 6. Method calls: DimensionType, GameOptions, BlockArgumentParser, ChunkGenerator/NoiseConfig, Chat, ResourceManager, StringIdentifiable, Method Renames
            // -----------------------------------------------------------------
            val streamHelpers = java.util.IdentityHashMap<ClassOrInterfaceDeclaration, String>()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.parentNode.isEmpty) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null)
                val scType = if (sc != null) resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    else mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                        resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                    }

                // GameOptions#<getter>().getValue() -> GameOptions.<field>
                // GameOptions#<getter>().setValue(x); -> GameOptions.<field> = x;
                if ((mc.nameAsString == "getValue" && mc.arguments.isEmpty()) ||
                    (mc.nameAsString == "setValue" && mc.arguments.size == 1 && mc.parentNode.orElse(null) is ExpressionStmt)
                ) {
                    val inner = sc as? MethodCallExpr
                    val innerSc = inner?.scope?.orElse(null)
                    if (inner != null && inner.arguments.isEmpty() && innerSc != null) {
                        val fieldName = GAME_OPTIONS_GETTER_TO_FIELD[inner.nameAsString]
                        if (fieldName != null) {
                            val innerScType = resolver.resolveExprType(innerSc, sdkIdx)?.replace('$', '.')
                            if (resolver.isSubtypeOf(innerScType, "net.minecraft.client.option.GameOptions", sdkIdx) &&
                                (targetIdx == null || targetIdx.hasField("net.minecraft.client.option.GameOptions", fieldName))
                            ) {
                                val before = mc.toString()
                                val fieldExpr = FieldAccessExpr(innerSc.clone(), fieldName)
                                if (mc.nameAsString == "getValue") {
                                    mc.replace(fieldExpr)
                                    mark("fabric.1192.game-options.getter-to-field", line, "Backport GameOptions#${inner.nameAsString}().getValue() to GameOptions.$fieldName", before, fieldExpr.toString())
                                } else {
                                    val assign = AssignExpr(fieldExpr, mc.arguments[0].clone(), AssignExpr.Operator.ASSIGN)
                                    mc.replace(assign)
                                    mark("fabric.1192.game-options.getter-to-field", line, "Backport GameOptions#${inner.nameAsString}().setValue(...) to GameOptions.$fieldName = ...", before, assign.toString())
                                }
                                continue
                            }
                        }
                    }
                }

                // BlockArgumentParser.block(registry, readerOrString, allowSnbt).blockState()
                // -> new BlockArgumentParser(reader, false).parse(allowSnbt).getBlockState()
                if (mc.nameAsString == "blockState" && mc.arguments.isEmpty()) {
                    val inner = sc as? MethodCallExpr
                    val innerSc = inner?.scope?.orElse(null)
                    if (inner != null && inner.nameAsString == "block" && inner.arguments.size == 3 && innerSc != null &&
                        resolver.resolveStaticTypeExpr(innerSc)?.replace('$', '.') == "net.minecraft.command.argument.BlockArgumentParser" &&
                        (targetIdx == null || targetIdx.hasMethod("net.minecraft.command.argument.BlockArgumentParser", "parse", "(Z)Lnet/minecraft/command/argument/BlockArgumentParser;"))
                    ) {
                        val inputArg = inner.arguments[1]
                        val allowSnbtArg = inner.arguments[2]
                        val inputType = resolver.resolveExprType(inputArg, sdkIdx)?.replace('$', '.')
                        val readerArg: Expression? = when {
                            inputType == "com.mojang.brigadier.StringReader" ||
                                (inputArg is ObjectCreationExpr && inputArg.type.nameAsString == "StringReader") -> inputArg.clone()
                            inputType == "java.lang.String" || inputArg is StringLiteralExpr ->
                                ObjectCreationExpr(null, classTypeNode(mc, "com.mojang.brigadier.StringReader", false), NodeList(inputArg.clone()))
                            else -> null
                        }
                        if (readerArg != null) {
                            val before = mc.toString()
                            val parserCtor = ObjectCreationExpr(
                                null,
                                classTypeNode(mc, "net.minecraft.command.argument.BlockArgumentParser", innerSc is FieldAccessExpr),
                                NodeList(readerArg, BooleanLiteralExpr(false))
                            )
                            val parsedCall = MethodCallExpr(parserCtor, "parse", NodeList(allowSnbtArg.clone()))
                            val getStateCall = MethodCallExpr(parsedCall, "getBlockState")
                            mc.replace(getStateCall)
                            mark("fabric.1192.block-arg-parser", line, "Backport BlockArgumentParser.block(...).blockState() to 1.18.2 new BlockArgumentParser(..., false).parse(...).getBlockState()", before, getStateCall.toString())
                        } else {
                            addUniqueRefusal("fabric.1192.block-arg-parser", line, "[NON_LOSSLESS_FEATURE] BlockArgumentParser.block() input '$inputArg' has unprovable type '$inputType'.")
                        }
                        continue
                    }
                }

                // ServerChunkManager#getNoiseConfig().getMultiNoiseSampler() -> getChunkGenerator().getMultiNoiseSampler()
                if (mc.nameAsString == "getMultiNoiseSampler" && mc.arguments.isEmpty()) {
                    val inner = sc as? MethodCallExpr
                    val innerSc = inner?.scope?.orElse(null)
                    if (inner != null && inner.nameAsString == "getNoiseConfig" && inner.arguments.isEmpty() && innerSc != null) {
                        val innerScType = resolver.resolveExprType(innerSc, sdkIdx)?.replace('$', '.')
                        if (resolver.isSubtypeOf(innerScType, "net.minecraft.server.world.ServerChunkManager", sdkIdx) &&
                            (targetIdx == null || targetIdx.hasMethod("net.minecraft.world.gen.chunk.ChunkGenerator", "getMultiNoiseSampler"))
                        ) {
                            val before = inner.toString()
                            inner.setName("getChunkGenerator")
                            mark("fabric.1192.chunk.noise-config-sampler", line, "Backport ServerChunkManager#getNoiseConfig().getMultiNoiseSampler() to getChunkGenerator().getMultiNoiseSampler()", before, inner.toString())
                            continue
                        }
                    }
                }

                // ResourceManager#findResources(dir, id -> id.getPath()...).keySet() -> 1.18.2 findResources(dir, path -> path...) (or LinkedHashSet if Set required)
                if (mc.nameAsString == "keySet" && mc.arguments.isEmpty() && sc is MethodCallExpr &&
                    sc.nameAsString == "findResources" && sc.arguments.size == 2
                ) {
                    val mgrExpr = sc.scope.orElse(null)
                    val mgrType = mgrExpr?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                    if (resolver.isSubtypeOf(mgrType, "net.minecraft.resource.ResourceManager", sdkIdx)) {
                        val pred = sc.arguments[1] as? LambdaExpr
                        if (pred == null || pred.parameters.size != 1) {
                            addUniqueRefusal("fabric.1192.resource.manager-api", line, "[NON_LOSSLESS_FEATURE] ResourceManager#findResources predicate '${sc.arguments[1]}' cannot be statically mapped to 1.18.2 Predicate<String>.")
                            continue
                        }
                        val predParam = pred.parameters[0].nameAsString
                        val predParamRefs = pred.body.findAll(NameExpr::class.java).filter { it.nameAsString == predParam }
                        val allGetPath = predParamRefs.isNotEmpty() && predParamRefs.all { nr ->
                            val p = nr.parentNode.orElse(null) as? MethodCallExpr
                            p != null && p.scope.orElse(null) === nr && p.nameAsString == "getPath" && p.arguments.isEmpty()
                        }
                        if (!allGetPath) {
                            addUniqueRefusal("fabric.1192.resource.manager-api", line, "[NON_LOSSLESS_FEATURE] ResourceManager#findResources predicate uses Identifier beyond getPath(); 1.18.2 only supplies path String.")
                            continue
                        }
                        val before = mc.toString()
                        for (nr in predParamRefs) {
                            val getPathCall = nr.parentNode.orElse(null) as? MethodCallExpr ?: continue
                            getPathCall.replace(NameExpr(predParam))
                        }
                        val parent = mc.parentNode.orElse(null)
                        val collectionSufficient = (parent is ForEachStmt && parent.iterable === mc) ||
                            (parent is MethodCallExpr && parent.scope.orElse(null) === mc &&
                                parent.nameAsString in setOf("stream", "forEach", "iterator", "size", "isEmpty", "contains", "containsAll", "toArray"))
                        val replacement: Expression = if (collectionSufficient) {
                            sc.clone()
                        } else {
                            ObjectCreationExpr(
                                null,
                                resolver.buildQualifiedType("java.util.LinkedHashSet").setDiamondOperator(),
                                NodeList(sc.clone())
                            )
                        }
                        mc.replace(replacement)
                        mark("fabric.1192.resource.manager-api", line, "Backport 1.19.2 ResourceManager#findResources(...).keySet() to 1.18.2 Collection<Identifier>", before, replacement.toString())
                        continue
                    }
                }

                // Standalone Resource#getReader() -> new BufferedReader(new InputStreamReader(res.getInputStream(), UTF_8))
                if (mc.nameAsString == "getReader" && mc.arguments.isEmpty() && sc != null &&
                    resolver.isSubtypeOf(scType, "net.minecraft.resource.Resource", sdkIdx)
                ) {
                    val before = mc.toString()
                    val readerExpr = StaticJavaParser.parseExpression<Expression>(
                        "new java.io.BufferedReader(new java.io.InputStreamReader(${sc.clone()}.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))"
                    )
                    mc.replace(readerExpr)
                    mark("fabric.1192.resource.manager-api", line, "Backport Resource#getReader() to UTF-8 BufferedReader over getInputStream()", before, readerExpr.toString())
                    continue
                }

                // DimensionType record accessors -> 1.18.2 getters
                if (scType == "net.minecraft.world.dimension.DimensionType" && mc.arguments.isEmpty()) {
                    if (mc.nameAsString in setOf("monsterSpawnLightTest", "monsterSpawnBlockLightLimit")) {
                        addUniqueRefusal("fabric.1192.dimension.record-accessors", line, "[NON_LOSSLESS_FEATURE] DimensionType#${mc.nameAsString}() was added in 1.19 and does not exist in 1.18.2.")
                        continue
                    }
                    val getter = DIMENSION_RECORD_TO_GETTER[mc.nameAsString]
                    if (getter != null) {
                        val before = mc.toString()
                        mc.setName(getter)
                        mark("fabric.1192.dimension.record-accessors", line, "Backport DimensionType#${mc.nameAsString}() to $getter()", before, mc.toString())
                        continue
                    }
                }

                // FabricDefaultAttributeRegistry.register(type, DefaultAttributeContainer) -> Builder in 1.18.2
                if (mc.nameAsString == "register" && mc.arguments.size == 2 && sc != null &&
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry"
                ) {
                    val attrArg = mc.arguments[1]
                    val attrType = resolver.resolveExprType(attrArg, sdkIdx)?.replace('$', '.')
                    if (attrArg is MethodCallExpr && attrArg.nameAsString == "build" && attrArg.arguments.isEmpty() && attrArg.scope.isPresent &&
                        (attrType == "net.minecraft.entity.attribute.DefaultAttributeContainer" || attrArg.scope.get().toString().contains("Attributes"))
                    ) {
                        val before = mc.toString()
                        attrArg.replace(attrArg.scope.get().clone())
                        mark("fabric.1192.fapi.default-attribute-registry", line, "Backport FabricDefaultAttributeRegistry.register(..., builder.build()) to 1.18.2 Builder overload", before, mc.toString())
                        continue
                    }
                    if (attrArg is MethodCallExpr && attrArg.arguments.isEmpty()) {
                        val hOwner = attrArg.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                            ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                                val pkg = cu.packageDeclaration.map { p -> p.nameAsString }.orElse("")
                                if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                            }
                        val hDecl = hOwner?.let { allTypes[it] as? ClassOrInterfaceDeclaration }
                        val hCu = hDecl?.findCompilationUnit()?.orElse(null)
                        val hFile = hCu?.let { fileByCu[it] }
                        val hResolver = hCu?.let {
                            if (it === cu) resolver else Fabric1192AstResolver(it, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSymbolSolver)
                        }
                        val hMethod = if (hDecl != null && hResolver != null) {
                            hDecl.methods.singleOrNull { md ->
                                md.isStatic && md.nameAsString == attrArg.nameAsString && md.parameters.isEmpty() && md.body.isPresent && (
                                    md in backportedAttrHelpers ||
                                        hResolver.resolveTypeFqn(md.type)?.replace('$', '.') == "net.minecraft.entity.attribute.DefaultAttributeContainer"
                                    )
                            }
                        } else null
                        if (hMethod != null && hFile != null && hCu != null && hResolver != null) {
                            if (hMethod !in backportedAttrHelpers) {
                                val stmts = hMethod.body.get().statements
                                val retStmt = stmts.singleOrNull() as? ReturnStmt
                                val retCall = retStmt?.expression?.orElse(null) as? MethodCallExpr
                                val onlyUsedInFdar = parsed.values.all { otherCu ->
                                    val otherRes = Fabric1192AstResolver(otherCu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSymbolSolver)
                                    otherCu.findAll(MethodCallExpr::class.java).all { call ->
                                        if (call.nameAsString != hMethod.nameAsString || call.arguments.isNotEmpty()) return@all true
                                        val cOwner = call.scope.orElse(null)?.let { otherRes.resolveStaticTypeExpr(it)?.replace('$', '.') }
                                        if (cOwner != hOwner) return@all true
                                        val pCall = call.parentNode.orElse(null) as? MethodCallExpr
                                        pCall != null && pCall.nameAsString == "register" && pCall.arguments.size == 2 && pCall.arguments[1] === call &&
                                            pCall.scope.orElse(null)?.let { otherRes.resolveStaticTypeExpr(it)?.replace('$', '.') } == "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry"
                                    }
                                }
                                if (retCall != null && retCall.nameAsString == "build" && retCall.arguments.isEmpty() && retCall.scope.isPresent && onlyUsedInFdar) {
                                    val beforeMd = hMethod.toString()
                                    val builderType = ClassOrInterfaceType(hMethod.type.clone() as ClassOrInterfaceType, "Builder")
                                    hMethod.setType(builderType)
                                    retCall.replace(retCall.scope.get().clone())
                                    backportedAttrHelpers.add(hMethod)
                                    markOnFile(hFile, "fabric.1192.fapi.default-attribute-registry", hMethod.begin.map { it.line }.orElse(1), "Backport single-caller DefaultAttributeContainer helper '${hMethod.nameAsString}()' to return DefaultAttributeContainer.Builder for 1.18.2", beforeMd, hMethod.toString())
                                    continue
                                } else {
                                    addUniqueRefusal("fabric.1192.fapi.default-attribute-registry", line, "[NON_LOSSLESS_FEATURE] FabricDefaultAttributeRegistry.register(..., $attrArg) passes DefaultAttributeContainer; Fabric API 1.18.2 requires DefaultAttributeContainer.Builder.")
                                    continue
                                }
                            } else {
                                continue
                            }
                        }
                    }
                    if (attrType == "net.minecraft.entity.attribute.DefaultAttributeContainer") {
                        addUniqueRefusal("fabric.1192.fapi.default-attribute-registry", line, "[NON_LOSSLESS_FEATURE] FabricDefaultAttributeRegistry.register(..., $attrArg) passes DefaultAttributeContainer; Fabric API 1.18.2 requires DefaultAttributeContainer.Builder.")
                        continue
                    }
                }

                // PlayerManager#broadcast(Text, boolean overlay) -> broadcast(Text, MessageType, Util.NIL_UUID)
                if (mc.nameAsString == "broadcast" && (mc.arguments.size == 2 || mc.arguments.size == 3) &&
                    resolver.isSubtypeOf(scType, "net.minecraft.server.PlayerManager", sdkIdx)
                ) {
                    val boolArg = mc.arguments.last() as? BooleanLiteralExpr
                    if (boolArg == null) {
                        addUniqueRefusal("fabric.1192.chat.player-manager-broadcast", line, "[NON_LOSSLESS_FEATURE] PlayerManager#broadcast with dynamic overlay boolean '${mc.arguments.last()}' requires explicit MessageType mapping.")
                    } else {
                        val before = mc.toString()
                        val msgTypeConst = if (boolArg.value) "GAME_INFO" else "SYSTEM"
                        val mtScope = typeScopeExpr(mc, "net.minecraft.network.MessageType", false)
                        val utilScope = typeScopeExpr(mc, "net.minecraft.util.Util", false)
                        val newArgs = NodeList<Expression>()
                        for (i in 0 until mc.arguments.size - 1) newArgs.add(mc.arguments[i].clone())
                        newArgs.add(FieldAccessExpr(mtScope, msgTypeConst))
                        newArgs.add(FieldAccessExpr(utilScope, "NIL_UUID"))
                        mc.setArguments(newArgs)
                        mark("fabric.1192.chat.player-manager-broadcast", line, "Backport PlayerManager#broadcast(..., ${boolArg.value}) to broadcast(..., MessageType.$msgTypeConst, Util.NIL_UUID)", before, mc.toString())
                    }
                    continue
                }

                // ResourceFactory/ResourceManager#getResourceOrThrow(id) -> getResource(id)
                if (mc.nameAsString == "getResourceOrThrow" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.resource.ResourceFactory", sdkIdx)
                ) {
                    val before = mc.toString()
                    mc.setName("getResource")
                    mark("fabric.1192.resource.manager-api", line, "Backport ResourceFactory#getResourceOrThrow(id) to getResource(id)", before, mc.toString())
                    continue
                }

                // StringIdentifiable.createCodec(Enum::values) -> 2-arg createCodec(Enum::values, name -> Arrays.stream(Enum.values())...)
                if (mc.nameAsString == "createCodec" && mc.arguments.size == 1 && sc != null &&
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.util.StringIdentifiable"
                ) {
                    val mref = mc.arguments[0] as? MethodReferenceExpr
                    if (mref != null && mref.identifier == "values" && mref.scope is TypeExpr) {
                        val enumExpr = mref.scope.toString()
                        val before = mc.toString()
                        val lookup = StaticJavaParser.parseExpression<Expression>(
                            "name -> java.util.Arrays.stream($enumExpr.values()).filter(v -> v.asString().equals(name)).findFirst().orElse(null)"
                        )
                        mc.addArgument(lookup)
                        mark("fabric.1192.codec.string-identifiable", line, "Backport 1-arg StringIdentifiable.createCodec($enumExpr::values) to 1.18.2 2-arg createCodec", before, mc.toString())
                    } else {
                        addUniqueRefusal("fabric.1192.codec.string-identifiable", line, "[NON_LOSSLESS_FEATURE] 1-arg StringIdentifiable.createCodec(${mc.arguments[0]}) without Enum::values requires explicit 1.18.2 lookup function.")
                    }
                    continue
                }

                // SpawnRestriction.register(entityType, loc, heightmap, pred) -> Fabric API SpawnRestrictionAccessor.callRegister(...)
                if (mc.nameAsString == "register" && mc.arguments.size == 4 && sc != null &&
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.entity.SpawnRestriction"
                ) {
                    if (!hasObjectBuilderDep) {
                        addUniqueRefusal(
                            "fabric.1192.fapi.spawn-restriction",
                            line,
                            "[UNSUPPORTED_LOADER_API] Backporting SpawnRestriction.register(...) via SpawnRestrictionAccessor.callRegister(...) requires full fabric-api or fabric-object-builder-api-v1 in build.gradle."
                        )
                        continue
                    }
                    if (targetIdx != null && !targetIdx.hasMethod("net.fabricmc.fabric.mixin.object.builder.SpawnRestrictionAccessor", "callRegister")) {
                        addUniqueRefusal(
                            "fabric.1192.fapi.spawn-restriction",
                            line,
                            "[MISSING_TARGET_SDK] Target 1.18.2 SDK lock is missing net.fabricmc.fabric.mixin.object.builder.SpawnRestrictionAccessor#callRegister (fabric-object-builder-api-v1)."
                        )
                        continue
                    }
                    val before = mc.toString()
                    val accessorScope = typeScopeExpr(mc, "net.fabricmc.fabric.mixin.object.builder.SpawnRestrictionAccessor", sc is FieldAccessExpr)
                    mc.setScope(accessorScope)
                    mc.setName("callRegister")
                    mark("fabric.1192.fapi.spawn-restriction", line, "Backport public 1.19.2 SpawnRestriction.register(...) to Fabric API 1.18.2 SpawnRestrictionAccessor.callRegister(...)", before, mc.toString())
                    continue
                }

                // Entity#hasPassenger(Predicate<Entity>) -> Entity#hasPassengerType(Predicate<Entity>) (leave Entity#hasPassenger(Entity) untouched!)
                if (mc.nameAsString == "hasPassenger" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.entity.Entity", sdkIdx)
                ) {
                    val arg0 = mc.arguments[0]
                    val argType = resolver.resolveExprType(arg0, sdkIdx)?.replace('$', '.')
                    val isPred = arg0 is LambdaExpr || arg0 is MethodReferenceExpr ||
                        resolver.isSubtypeOf(argType, "java.util.function.Predicate", sdkIdx)
                    if (isPred) {
                        val before = mc.toString()
                        mc.setName("hasPassengerType")
                        mark("fabric.1192.entity.has-passenger-predicate", line, "Backport Entity#hasPassenger(Predicate) to Entity#hasPassengerType(Predicate)", before, mc.toString())
                    }
                    continue
                }

                // MathHelper.stream(seed, lo, hi[, step]) -> inline exact 1.19.2 bytecode helper __mpMathHelperStream(...)
                if (mc.nameAsString == "stream" && (mc.arguments.size == 3 || mc.arguments.size == 4) && sc != null &&
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == "net.minecraft.util.math.MathHelper" &&
                    (targetIdx == null || !targetIdx.hasMethod("net.minecraft.util.math.MathHelper", "stream"))
                ) {
                    val owner = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val fqn = owner?.fullyQualifiedName?.orElse(null)
                    val anonymous = generateSequence(mc.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .takeWhile { it !== owner }.any {
                            it is ObjectCreationExpr && it.anonymousClassBody.isPresent ||
                                it is com.github.javaparser.ast.body.TypeDeclaration<*>
                        }
                    if (owner == null || fqn == null || owner.isInterface || anonymous ||
                        owner.parentNode.orElse(null) !== cu ||
                        !resolver.isSimpleNameSafeAt(mc, owner.nameAsString, fqn, false, false)) {
                        addUniqueRefusal("fabric.1192.math.helper-stream", line, "Ambiguous lexical owner for MathHelper.stream")
                        continue
                    }
                    val helper = streamHelpers.getOrPut(owner) {
                        val used = cu.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                            .mapTo(mutableSetOf()) { it.identifier }
                        val parents = resolver.collectHierarchyFqns(owner, sdkIdx)
                        val fresh = generateSequence(0) { it + 1 }.map {
                            if (it == 0) "__mpMathHelperStream" else "__mpMathHelperStream$it"
                        }.first { candidate -> candidate !in used && parents.none { parent ->
                            sdkIdx?.hasMethod(parent, candidate) == true ||
                                (allTypes[parent] as? ClassOrInterfaceDeclaration)?.methods?.any { it.nameAsString == candidate } == true
                        } }
                        owner.addMember(StaticJavaParser.parseBodyDeclaration(MATH_HELPER_STREAM_BODY.trim()
                            .replace("__mpMathHelperStream", fresh)))
                        fresh
                    }
                    val before = mc.toString()
                    mc.setScope(NameExpr(owner.nameAsString))
                    mc.setName(helper)
                    if (mc.arguments.size == 3) mc.addArgument(StaticJavaParser.parseExpression<Expression>("1"))
                    mark("fabric.1192.math.helper-stream", line, "Backport MathHelper.stream on its lexical owner", before, mc.toString())
                    continue
                }

                // Screen#clearAndInit() -> { clearChildren(); setFocused(null); init(); } (exact 1.19.2 bytecode)
                if (mc.nameAsString == "clearAndInit" && mc.arguments.isEmpty() && (sc == null || sc is ThisExpr)) {
                    val parentStmt = mc.parentNode.orElse(null) as? ExpressionStmt
                    if (parentStmt != null && resolver.isSubtypeOf(scType, "net.minecraft.client.gui.screen.Screen", sdkIdx)) {
                        val before = parentStmt.toString()
                        val recv = if (sc is ThisExpr) "this." else ""
                        val block = StaticJavaParser.parseBlock("{ ${recv}clearChildren(); ${recv}setFocused(null); ${recv}init(); }")
                        parentStmt.replace(block)
                        mark("fabric.1192.gui.screen-clear-and-init", line, "Backport Screen#clearAndInit() to exact 1.18.2 sequence clearChildren(); setFocused(null); init();", before, block.toString())
                        continue
                    }
                }

                // 1.19.2 ServerMetadata signed chat preview methods have no 1.18.2 equivalent
                if (mc.nameAsString in SERVER_METADATA_CHAT_SIGNING_METHODS &&
                    resolver.isSubtypeOf(scType, "net.minecraft.server.ServerMetadata", sdkIdx)
                ) {
                    addUniqueRefusal(
                        "fabric.1192.refusal.non-lossless",
                        line,
                        "[NON_LOSSLESS_FEATURE] ServerMetadata#${mc.nameAsString}(...) is a 1.19.2 signed-chat preview API absent in 1.18.2."
                    )
                    continue
                }

                // Exact 1-to-1 inverse method renames
                for (spec in METHOD_RENAMES) {
                    if (mc.nameAsString != spec.oldName || mc.arguments.size != spec.arity) continue
                    val matched = if (spec.isStatic) {
                        sc != null && resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == spec.ownerFqn
                    } else {
                        resolver.isSubtypeOf(scType, spec.ownerFqn, sdkIdx)
                    }
                    if (matched) {
                        val before = mc.toString()
                        mc.setName(spec.newName)
                        mark("fabric.1192.api.method-rename", line, "Backport ${spec.ownerFqn.substringAfterLast('.')}#${spec.oldName} to ${spec.newName}", before, mc.toString())
                        break
                    }
                }
            }

            // -----------------------------------------------------------------
            // 7. Override & Mixin handler backports: WorldRenderer#processWorldEvent, AbstractBlock#onStacksDropped 5->4, EntryListWidget#renderList 4->6
            // -----------------------------------------------------------------
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val targetsWorldRenderer = cls.annotations.any { ann ->
                    val an = ann.nameAsString
                    if (an != "Mixin" && an != "org.spongepowered.asm.mixin.Mixin") return@any false
                    val ce = when (ann) {
                        is SingleMemberAnnotationExpr -> ann.memberValue as? ClassExpr
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                        else -> null
                    }
                    ce != null && resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.client.render.WorldRenderer"
                }
                if (targetsWorldRenderer &&
                    (targetIdx == null || targetIdx.hasMethod("net.minecraft.client.render.WorldRenderer", "processWorldEvent", "(Lnet/minecraft/entity/player/PlayerEntity;ILnet/minecraft/util/math/BlockPos;I)V"))
                ) {
                    for (md in cls.methods) {
                        val hookAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                            it.nameAsString in setOf("Redirect", "Inject", "org.spongepowered.asm.mixin.injection.Redirect", "org.spongepowered.asm.mixin.injection.Inject")
                        } ?: continue
                        val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val methodRaw = extractConstString(methodPair.value) ?: continue
                        if (methodRaw != "processWorldEvent" && methodRaw != "processWorldEvent(ILnet/minecraft/util/math/BlockPos;I)V") continue
                        val line = md.begin.map { it.line }.orElse(1)
                        val isInject = hookAnn.nameAsString.endsWith("Inject")
                        if (methodRaw == "processWorldEvent(ILnet/minecraft/util/math/BlockPos;I)V") {
                            methodPair.setValue(StringLiteralExpr("processWorldEvent(Lnet/minecraft/entity/player/PlayerEntity;ILnet/minecraft/util/math/BlockPos;I)V"))
                        }
                        val params = md.parameters
                        val insertIdx: Int? = if (isInject && params.size >= 4) {
                            val t0 = resolver.resolveTypeFqn(params[0].type)?.replace('$', '.')
                            val t1 = resolver.resolveTypeFqn(params[1].type)?.replace('$', '.')
                            val t2 = resolver.resolveTypeFqn(params[2].type)?.replace('$', '.')
                            if (t0 == "int" && t1 == "net.minecraft.util.math.BlockPos" && t2 == "int") 0 else null
                        } else if (!isInject && params.size >= 3) {
                            val n = params.size
                            val tm3 = resolver.resolveTypeFqn(params[n - 3].type)?.replace('$', '.')
                            val tm2 = resolver.resolveTypeFqn(params[n - 2].type)?.replace('$', '.')
                            val tm1 = resolver.resolveTypeFqn(params[n - 1].type)?.replace('$', '.')
                            val prev = if (n >= 4) resolver.resolveTypeFqn(params[n - 4].type)?.replace('$', '.') else null
                            if (tm3 == "int" && tm2 == "net.minecraft.util.math.BlockPos" && tm1 == "int" &&
                                prev != "net.minecraft.entity.player.PlayerEntity"
                            ) n - 3 else null
                        } else null
                        if (insertIdx != null) {
                            val before = md.declarationAsString
                            val playerType = classTypeNode(md, "net.minecraft.entity.player.PlayerEntity", false)
                            params.add(insertIdx, Parameter(playerType, "__mpSourcePlayer"))
                            mark("fabric.1192.mixin.world-renderer-process-world-event", line, "Insert 1.18.2 PlayerEntity leading parameter into WorldRenderer#processWorldEvent Mixin handler", before, md.declarationAsString)
                        }
                    }
                }
                val targetsMinecraftClient = cls.annotations.any { ann ->
                    val an = ann.nameAsString
                    if (an != "Mixin" && an != "org.spongepowered.asm.mixin.Mixin") return@any false
                    val ce = when (ann) {
                        is SingleMemberAnnotationExpr -> ann.memberValue as? ClassExpr
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                        else -> null
                    }
                    ce != null && resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.client.MinecraftClient"
                }
                if (targetsMinecraftClient &&
                    (targetIdx == null || targetIdx.hasMethod("net.minecraft.client.MinecraftClient", "startIntegratedServer", "(Ljava/lang/String;)V"))
                ) {
                    val droppedImportCandidates = linkedSetOf<String>()
                    for (md in cls.methods) {
                        val hookAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } ?: continue
                        val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val methodRaw = extractConstString(methodPair.value) ?: continue
                        val explicit1192Desc = "startIntegratedServer(Ljava/lang/String;Lnet/minecraft/world/level/storage/LevelStorage\$Session;Lnet/minecraft/resource/ResourcePackManager;Lnet/minecraft/server/SaveLoader;)V"
                        if (methodRaw != "startIntegratedServer" && methodRaw != explicit1192Desc) continue
                        val params = md.parameters
                        if (params.size != 5) continue
                        val t0 = resolver.resolveTypeFqn(params[0].type)?.replace('$', '.')
                        val t1 = resolver.resolveTypeFqn(params[1].type)?.replace('$', '.')
                        val t2 = resolver.resolveTypeFqn(params[2].type)?.replace('$', '.')
                        val t3 = resolver.resolveTypeFqn(params[3].type)?.replace('$', '.')
                        val t4 = resolver.resolveTypeFqn(params[4].type)?.replace('$', '.')
                        if (t0 != "java.lang.String" ||
                            t1 != "net.minecraft.world.level.storage.LevelStorage.Session" ||
                            t2 != "net.minecraft.resource.ResourcePackManager" ||
                            t3 != "net.minecraft.server.SaveLoader" ||
                            t4?.endsWith("CallbackInfo") != true
                        ) continue
                        val line = md.begin.map { it.line }.orElse(1)
                        val extraNames = listOf(params[1].nameAsString, params[2].nameAsString, params[3].nameAsString)
                        val body = md.body.orElse(null)
                        val usedExtra = extraNames.firstOrNull { pname ->
                            body?.findAll(NameExpr::class.java)?.any { it.nameAsString == pname } == true
                        }
                        if (usedExtra != null) {
                            addUniqueRefusal(
                                "fabric.1192.mixin.mc-start-integrated-server",
                                line,
                                "[NON_LOSSLESS_FEATURE] @Inject on MinecraftClient#startIntegratedServer uses 1.19.2 parameter '$usedExtra' unavailable in 1.18.2 startIntegratedServer(String)."
                            )
                        } else {
                            val before = md.declarationAsString
                            if (methodRaw == explicit1192Desc) {
                                methodPair.setValue(StringLiteralExpr("startIntegratedServer(Ljava/lang/String;)V"))
                            }
                            params.removeAt(3)
                            params.removeAt(2)
                            params.removeAt(1)
                            droppedImportCandidates.addAll(
                                listOf(
                                    "net.minecraft.world.level.storage.LevelStorage",
                                    "net.minecraft.resource.ResourcePackManager",
                                    "net.minecraft.server.SaveLoader",
                                )
                            )
                            mark(
                                "fabric.1192.mixin.mc-start-integrated-server",
                                line,
                                "Backport @Inject on MinecraftClient#startIntegratedServer from 4-arg 1.19.2 signature to 1-arg 1.18.2 signature",
                                before,
                                md.declarationAsString,
                            )
                        }
                    }
                    for (impFqn in droppedImportCandidates) {
                        val simple = impFqn.substringAfterLast('.')
                        val stillReferenced = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                            cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                        if (!stillReferenced) {
                            cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == impFqn }
                                .toList().forEach { it.remove() }
                        }
                    }
                }
                val targetsClientMain = cls.annotations.any { ann ->
                    val an = ann.nameAsString
                    if (an != "Mixin" && an != "org.spongepowered.asm.mixin.Mixin") return@any false
                    val ce = when (ann) {
                        is SingleMemberAnnotationExpr -> ann.memberValue as? ClassExpr
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                        else -> null
                    }
                    ce != null && resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.client.main.Main"
                }
                if (targetsClientMain &&
                    (targetIdx == null || (
                        targetIdx.hasMethod("net.minecraft.client.main.Main", "main", "([Ljava/lang/String;)V") &&
                            !targetIdx.hasMethod("net.minecraft.client.main.Main", "main", "([Ljava/lang/String;Z)V")
                        ))
                ) {
                    for (md in cls.methods) {
                        val hookAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } ?: continue
                        val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val methodRaw = extractConstString(methodPair.value) ?: continue
                        if (methodRaw != "main([Ljava/lang/String;Z)V") continue
                        val line = md.begin.map { it.line }.orElse(1)
                        val capturesRemovedBool = md.parameters.size >= 3 &&
                            resolver.resolveTypeFqn(md.parameters[1].type)?.replace('$', '.') == "boolean"
                        if (capturesRemovedBool) {
                            addUniqueRefusal(
                                "fabric.1192.mixin.client-main",
                                line,
                                "[NON_LOSSLESS_FEATURE] @Inject on Main#main([Ljava/lang/String;Z)V captures 1.19.2 boolean parameter absent in 1.18.2 Main#main([Ljava/lang/String;)V."
                            )
                        } else {
                            methodPair.setValue(StringLiteralExpr("main([Ljava/lang/String;)V"))
                            mark(
                                "fabric.1192.mixin.client-main",
                                line,
                                "Backport @Inject target Main#main([Ljava/lang/String;Z)V to 1.18.2 Main#main([Ljava/lang/String;)V",
                                "main([Ljava/lang/String;Z)V",
                                "main([Ljava/lang/String;)V",
                            )
                        }
                    }
                }
                val targetsBgRenderer = cls.annotations.any { ann ->
                    val an = ann.nameAsString
                    if (an != "Mixin" && an != "org.spongepowered.asm.mixin.Mixin") return@any false
                    val ce = when (ann) {
                        is SingleMemberAnnotationExpr -> ann.memberValue as? ClassExpr
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                        else -> null
                    }
                    ce != null && resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.client.render.BackgroundRenderer"
                }
                if (targetsBgRenderer &&
                    (targetIdx == null || targetIdx.hasMethod("net.minecraft.client.render.BackgroundRenderer", "applyFog", "(Lnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/BackgroundRenderer\$FogType;FZ)V"))
                ) {
                    for (md in cls.methods) {
                        val hookAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } ?: continue
                        val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val methodRaw = extractConstString(methodPair.value) ?: continue
                        val explicit1192Desc = "applyFog(Lnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/BackgroundRenderer\$FogType;FZF)V"
                        if (methodRaw != "applyFog" && methodRaw != explicit1192Desc) continue
                        val params = md.parameters
                        if (params.size != 6) continue
                        val t0 = resolver.resolveTypeFqn(params[0].type)?.replace('$', '.')
                        val t1 = resolver.resolveTypeFqn(params[1].type)?.replace('$', '.')
                        val t2 = resolver.resolveTypeFqn(params[2].type)?.replace('$', '.')
                        val t3 = resolver.resolveTypeFqn(params[3].type)?.replace('$', '.')
                        val t4 = resolver.resolveTypeFqn(params[4].type)?.replace('$', '.')
                        val t5 = resolver.resolveTypeFqn(params[5].type)?.replace('$', '.')
                        if (t0 != "net.minecraft.client.render.Camera" ||
                            t1 != "net.minecraft.client.render.BackgroundRenderer.FogType" ||
                            t2 != "float" ||
                            t3 != "boolean" ||
                            t4 != "float" ||
                            t5?.endsWith("CallbackInfo") != true
                        ) continue
                        val line = md.begin.map { it.line }.orElse(1)
                        val tickDeltaName = params[4].nameAsString
                        val usesTickDelta = md.body.orElse(null)?.findAll(NameExpr::class.java)?.any { it.nameAsString == tickDeltaName } == true
                        if (usesTickDelta) {
                            addUniqueRefusal(
                                "fabric.1192.mixin.background-renderer-apply-fog",
                                line,
                                "[NON_LOSSLESS_FEATURE] @Inject on BackgroundRenderer#applyFog uses 1.19.2 float tickDelta parameter '$tickDeltaName' unavailable in 1.18.2."
                            )
                        } else {
                            val before = md.declarationAsString
                            if (methodRaw == explicit1192Desc) {
                                methodPair.setValue(StringLiteralExpr("applyFog(Lnet/minecraft/client/render/Camera;Lnet/minecraft/client/render/BackgroundRenderer\$FogType;FZ)V"))
                            }
                            params.removeAt(4)
                            mark(
                                "fabric.1192.mixin.background-renderer-apply-fog",
                                line,
                                "Backport @Inject on BackgroundRenderer#applyFog dropping unused 1.19.2 float tickDelta parameter",
                                before,
                                md.declarationAsString,
                            )
                        }
                    }
                }
                val targetsLightmap = cls.annotations.any { ann ->
                    val an = ann.nameAsString
                    if (an != "Mixin" && an != "org.spongepowered.asm.mixin.Mixin") return@any false
                    val ce = when (ann) {
                        is SingleMemberAnnotationExpr -> ann.memberValue as? ClassExpr
                        is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? ClassExpr
                        else -> null
                    }
                    ce != null && resolver.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.client.render.LightmapTextureManager"
                }
                if (targetsLightmap) {
                    for (md in cls.methods) {
                        val hookAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                            it.nameAsString == "Inject" || it.nameAsString == "org.spongepowered.asm.mixin.injection.Inject"
                        } ?: continue
                        val methodPair = hookAnn.pairs.firstOrNull { it.nameAsString == "method" } ?: continue
                        val methodExprs = when (val mv = methodPair.value) {
                            is ArrayInitializerExpr -> mv.values.toList()
                            else -> listOf(mv)
                        }
                        val targetsUpdate = methodExprs.any { ex ->
                            val raw = extractConstString(ex) ?: return@any false
                            raw == "update" || raw == "update(F)V" || raw.endsWith(";update(F)V")
                        }
                        if (!targetsUpdate) continue
                        val localsPair = hookAnn.pairs.firstOrNull { it.nameAsString == "locals" } ?: continue
                        val localsText = localsPair.value.toString().trim()
                        if (localsText.endsWith("NO_CAPTURE")) continue
                        addUniqueRefusal(
                            "fabric.1192.mixin.lightmap-lvt-capture",
                            md.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] @Inject on LightmapTextureManager#update with '$localsText' captures 1.19.2 Darkness-effect LVT slots that do not exist in 1.18.2."
                        )
                    }
                }
                val parents = resolver.collectHierarchyFqns(cls, sdkIdx)
                if ("net.minecraft.client.gui.widget.EntryListWidget" in parents) {
                    val has4ArgOverride = cls.methods.any { it.nameAsString == "renderList" && it.parameters.size == 4 }
                    if (has4ArgOverride) {
                        for (md in cls.methods) {
                            if (md.nameAsString == "renderList" && md.parameters.size == 4) {
                                val before = md.declarationAsString
                                md.parameters.add(1, Parameter(PrimitiveType.intType(), "__mpRowLeft"))
                                md.parameters.add(2, Parameter(PrimitiveType.intType(), "__mpRowTop"))
                                mark("fabric.1192.gui.entry-list-render-list", md.begin.map { it.line }.orElse(1), "Backport 4-arg EntryListWidget#renderList override to 1.18.2 6-arg signature", before, md.declarationAsString)
                            }
                        }
                        for (call in cls.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString != "renderList" || call.arguments.size != 4) continue
                            val csc = call.scope.orElse(null)
                            if (csc != null && csc !is ThisExpr && csc !is SuperExpr) continue
                            val before = call.toString()
                            call.arguments.add(1, StaticJavaParser.parseExpression("this.getRowLeft()"))
                            call.arguments.add(2, StaticJavaParser.parseExpression("this.top + 4 - (int) this.getScrollAmount()"))
                            mark("fabric.1192.gui.entry-list-render-list", call.begin.map { it.line }.orElse(1), "Backport 4-arg EntryListWidget#renderList call to 1.18.2 6-arg call", before, call.toString())
                        }
                    }
                }
                if ("net.minecraft.block.AbstractBlock" in parents || "net.minecraft.block.Block" in parents) {
                    for (md in cls.methods) {
                        if (md.nameAsString != "onStacksDropped" || md.parameters.size != 5) continue
                        val dropExpName = md.parameters[4].nameAsString
                        val body = md.body.orElse(null)
                        val line = md.begin.map { it.line }.orElse(1)
                        val owner = cls.extendedTypes.singleOrNull()?.let { resolver.resolveTypeFqn(it) }
                        val params = listOf("net.minecraft.block.BlockState", "net.minecraft.server.world.ServerWorld",
                            "net.minecraft.util.math.BlockPos", "net.minecraft.item.ItemStack", "boolean")
                        val prefix = "(Lnet/minecraft/block/BlockState;Lnet/minecraft/server/world/ServerWorld;" +
                            "Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/item/ItemStack;"
                        val superCalls = body?.findAll(MethodCallExpr::class.java)?.filter {
                            it.nameAsString == "onStacksDropped" && it.scope.orElse(null) is SuperExpr
                        }.orEmpty()
                        val forwarded = superCalls.all { call ->
                            call.arguments.size == 5 && call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === cls &&
                                call.findAncestor(ObjectCreationExpr::class.java).isEmpty &&
                                (call.scope.get() as SuperExpr).typeName.isEmpty &&
                                params.indices.all { index ->
                                    (call.arguments[index] as? NameExpr)?.nameAsString == md.parameters[index].nameAsString
                                }
                        }
                        val exact = owner != null && owner in setOf("net.minecraft.block.Block", "net.minecraft.block.AbstractBlock") &&
                            owner !in allTypes && md.isPublic && !md.isStatic && md.type.isVoidType && body != null &&
                            md.parameters.none { it.isVarArgs } && md.parameters.map { resolver.resolveTypeFqn(it.type) } == params &&
                            cls.methods.none { it.nameAsString == md.nameAsString && it.parameters.size == 4 } &&
                            sdkIdx?.publicInstanceMethod(owner, md.nameAsString, prefix + "Z)V") == true &&
                            targetIdx?.publicInstanceMethod(owner, md.nameAsString, prefix + ")V") == true
                        if (!exact || !forwarded || body?.findAll(NameExpr::class.java)?.any { ref ->
                                ref.nameAsString == dropExpName && superCalls.none { it.arguments[4] === ref }
                            } != false) {
                            addUniqueRefusal("fabric.1192.block.on-stacks-dropped", line,
                                "[NON_LOSSLESS_FEATURE] Unproved onStacksDropped signature or non-forwarded flag '$dropExpName'.")
                            continue
                        }
                        val before = md.declarationAsString
                        md.parameters.removeAt(4)
                        superCalls.forEach { it.arguments.removeAt(4) }
                        mark("fabric.1192.block.on-stacks-dropped", line, "Backport verified AbstractBlock override", before, md.declarationAsString)
                    }
                }
            }

            // -----------------------------------------------------------------
            // 8. Declarative 1-to-1 reverse class-renames table
            // -----------------------------------------------------------------
            val importedTargetFqns = linkedSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                activeClassRenames[imp.nameAsString]?.let { importedTargetFqns.add(it) }
            }
            if (activeClassRenames.isNotEmpty()) {
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    val newFqn = activeClassRenames[scopeFqn] ?: continue
                    if (fa.scope is FieldAccessExpr || scopeFqn.substringAfterLast('.') != newFqn.substringAfterLast('.')) {
                        val before = fa.toString()
                        fa.setScope(typeScopeExpr(fa, newFqn, fa.scope is FieldAccessExpr))
                        mark("fabric.1192.api.class-rename", fa.begin.map { it.line }.orElse(1), "Backport static class reference $scopeFqn -> $newFqn", before, fa.toString())
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scopeFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                    val newFqn = activeClassRenames[scopeFqn] ?: continue
                    if (sc is FieldAccessExpr || scopeFqn.substringAfterLast('.') != newFqn.substringAfterLast('.')) {
                        val before = mc.toString()
                        mc.setScope(typeScopeExpr(mc, newFqn, sc is FieldAccessExpr))
                        mark("fabric.1192.api.class-rename", mc.begin.map { it.line }.orElse(1), "Backport static class call $scopeFqn -> $newFqn", before, mc.toString())
                    }
                }
                resolver.rewriteTypeReferences(activeClassRenames, importedTargetFqns) { fromFqn, toFqn, line ->
                    mark("fabric.1192.api.class-rename", line, "Backport class type $fromFqn -> $toFqn", fromFqn, toFqn)
                }
                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val oldFqn = imp.nameAsString
                    val newFqn = activeClassRenames[oldFqn] ?: continue
                    val line = imp.begin.map { it.line }.orElse(1)
                    if (newFqn in importedTargetFqns && cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == newFqn }) {
                        imp.setName(newFqn)
                        mark("fabric.1192.api.class-rename", line, "Update import $oldFqn -> $newFqn", oldFqn, newFqn)
                    } else {
                        imp.remove()
                        mark("fabric.1192.api.class-rename", line, "Remove backported import $oldFqn", oldFqn, "(removed)")
                    }
                }
            }

            // -----------------------------------------------------------------
            // 8b. Declarative 1-to-1 static field renames (SDK-verified when targetIdx present)
            // -----------------------------------------------------------------
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                val newField = STATIC_FIELD_RENAMES[ownerFqn to fa.nameAsString] ?: continue
                if (targetIdx != null && !targetIdx.hasField(ownerFqn, newField)) continue
                val before = fa.toString()
                fa.setName(newField)
                mark(
                    "fabric.1192.api.field-rename",
                    fa.begin.map { it.line }.orElse(1),
                    "Backport static field ${ownerFqn.substringAfterLast('.')}.${before.substringAfterLast('.')} to $newField",
                    before,
                    fa.toString(),
                )
            }

            // -----------------------------------------------------------------
            // 9. Paired-SDK bytecode guard: fail-closed on 1.19.2-only vanilla constants & unrewritten 1.19.2 APIs
            // -----------------------------------------------------------------
            if (sdkIdx != null && targetIdx != null) {
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    if (ownerFqn !in SDK_CHECKED_CONSTANT_HOLDERS) continue
                    val fieldName = fa.nameAsString
                    if (sdkIdx.hasField(ownerFqn, fieldName) && !targetIdx.hasField(ownerFqn, fieldName)) {
                        addUniqueRefusal(
                            "fabric.1192.refusal.missing-target-member",
                            fa.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] ${ownerFqn.substringAfterLast('.')}.$fieldName exists in Minecraft 1.19.2 but does not exist in Minecraft 1.18.2."
                        )
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString == "stacks") {
                    val scType = resolver.resolveExprType(fa.scope, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.inventory.SimpleInventory", sdkIdx) &&
                        (targetIdx == null || targetIdx.isPrivateField("net.minecraft.inventory.SimpleInventory", "stacks"))
                    ) {
                        addUniqueRefusal(
                            "fabric.1192.refusal.non-lossless",
                            fa.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] SimpleInventory.stacks is private in Minecraft 1.18.2 and has no public accessor."
                        )
                    }
                }
            }
            val seededSoundPackets = mapOf(
                "net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket" to 8,
                "net.minecraft.network.packet.s2c.play.PlaySoundFromEntityS2CPacket" to 5,
                "net.minecraft.network.packet.s2c.play.PlaySoundIdS2CPacket" to 8,
            )
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val seededArity = seededSoundPackets[fqn] ?: continue
                if (oce.arguments.size != seededArity) continue
                if (targetIdx != null && targetIdx.findConstructorsByArity(fqn, seededArity).isNotEmpty()) continue
                addUniqueRefusal(
                    "fabric.1192.refusal.missing-target-member",
                    oce.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] ${fqn.substringAfterLast('.')} $seededArity-arg constructor with deterministic sound seed does not exist in Minecraft 1.18.2."
                )
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val sc = mc.scope.orElse(null) ?: continue
                if (mc.nameAsString == "getNoiseConfig" && mc.arguments.isEmpty()) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.server.world.ServerChunkManager", sdkIdx)) {
                        addUniqueRefusal(
                            "fabric.1192.refusal.missing-target-member",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] ServerChunkManager#getNoiseConfig() was added in 1.19 and has no general 1.18.2 equivalent."
                        )
                    }
                } else if (mc.nameAsString == "getHostProfile" && mc.arguments.isEmpty()) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.server.MinecraftServer", sdkIdx)) {
                        addUniqueRefusal(
                            "fabric.1192.refusal.missing-target-member",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] MinecraftServer#getHostProfile() was introduced in 1.19 and has no lossless 1.18.2 equivalent."
                        )
                    }
                }
            }
        }

        for (mf in modifiedFiles) {
            parsed[mf]?.let { pendingWrites[mf.toAbsolutePath().normalize()] = it.toString() }
        }

        if (refusals.isNotEmpty()) {
            sdk.recordRefusal()
        } else if (!sdk.hasPriorRefusal) {
            for ((p, content) in pendingWrites) sdk.stageWrite(p, content)
            if (write && !sdk.deferFlush) sdk.flushStagedWrites()
        }

        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    private fun extractConstString(expr: Expression): String? = when (expr) {
        is StringLiteralExpr -> expr.value
        is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
            val l = extractConstString(expr.left)
            val r = extractConstString(expr.right)
            if (l != null && r != null) l + r else null
        } else null
        else -> null
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
