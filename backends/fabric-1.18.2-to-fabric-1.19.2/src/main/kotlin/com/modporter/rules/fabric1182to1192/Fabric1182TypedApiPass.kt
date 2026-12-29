package com.modporter.rules.fabric1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.EmptyStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import com.modporter.rules.fabric1182to1192.Fabric1182SdkContext.BytecodeIndex
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Type-safe JavaParser AST + paired-SDK bytecode migration pass for Yarn Fabric 1.18.2 -> Fabric 1.19.2.
 * Every rule operates on parsed AST + JLS-resolved types/imports, respects lexical shadowing,
 * comments, and string literals, and emits explicit categorized refusals whenever no lossless
 * target mapping exists.
 */
internal class Fabric1182TypedApiPass(
    private val sdk: Fabric1182SdkContext,
    edits: Fabric1182Edits? = null,
) : Fabric1182PlannedPass(edits) {
    override val name = "Fabric 1.18.2 -> 1.19.2 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.1182.text-component-factory",
        "fabric.1182.text-component-type",
        "fabric.1182.text-empty",
        "fabric.1182.text.shallow-copy",
        "fabric.1182.text.as-string",
        "fabric.1182.text.instanceof-content",
        "fabric.1182.api.class-rename",
        "fabric.1182.api.method-rename",
        "fabric.1182.dimension.record-accessors",
        "fabric.1182.player.public-key-ctor",
        "fabric.1182.world.mixin-super-ctor",
        "fabric.1182.mixin.dropped-target-param",
        "fabric.1182.command.block-argument-parser",
        "fabric.1182.command.registry-access-arg",
        "fabric.1182.biome.exact-category-tag",
        "fabric.1182.server.singleplayer-host",
        "fabric.1182.options.simple-option-getter",
        "fabric.1182.chat.send-system-message",
        "fabric.1182.chat.player-manager-broadcast",
        "fabric.1182.chat.client-send-chat",
        "fabric.1182.chat.hud-api",
        "fabric.1182.codec.string-identifiable",
        "fabric.1182.resource.manager-api",
        "fabric.1182.resource.non-closeable",
        "fabric.1182.block.on-stacks-dropped",
        "fabric.1182.screen.transfer-slot",
        "fabric.1182.fapi.command-v2",
        "fabric.1182.fapi.renderer-v1-static",
        "fabric.1182.fapi.transfer-v1",
        "fabric.1182.refusal.non-lossless",
        "fabric.1182.refusal.unsupported-loader-api",
        Fabric1182RandomRewriter.RULE_OVERRIDE_PARAM,
        Fabric1182RandomRewriter.RULE_CALL_ARG,
        Fabric1182RandomRewriter.RULE_LOCAL_PROPAGATION,
        Fabric1182RandomRewriter.RULE_NEXT_FLOAT_BOUND,
        Fabric1182RandomRewriter.RULE_MIXIN_TARGET,
    )

    companion object {
        private val TEXT_CTOR_FACTORIES = mapOf(
            "net.minecraft.text.LiteralText" to "literal",
            "net.minecraft.text.TranslatableText" to "translatable",
            "net.minecraft.text.KeybindText" to "keybind",
            "net.minecraft.text.SelectorText" to "selector",
            "net.minecraft.text.ScoreText" to "score",
        )

        private val NBT_TEXT_DATA_SOURCES = mapOf(
            "net.minecraft.text.NbtText.BlockNbtText" to "net.minecraft.text.BlockNbtDataSource",
            "net.minecraft.text.NbtText.EntityNbtText" to "net.minecraft.text.EntityNbtDataSource",
            "net.minecraft.text.NbtText.StorageNbtText" to "net.minecraft.text.StorageNbtDataSource",
        )

        private val TEXT_SUBCLASSES_TO_MUTABLE = mapOf(
            "net.minecraft.text.LiteralText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.TranslatableText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.KeybindText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.SelectorText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.ScoreText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.BaseText" to "net.minecraft.text.MutableText",
        )

        private val TEXT_INSTANCEOF_TO_CONTENT = mapOf(
            "net.minecraft.text.LiteralText" to "net.minecraft.text.LiteralTextContent",
            "net.minecraft.text.TranslatableText" to "net.minecraft.text.TranslatableTextContent",
            "net.minecraft.text.KeybindText" to "net.minecraft.text.KeybindTextContent",
            "net.minecraft.text.SelectorText" to "net.minecraft.text.SelectorTextContent",
            "net.minecraft.text.ScoreText" to "net.minecraft.text.ScoreTextContent",
        )

        /**
         * Exact 1-to-1 vanilla Biome.Category -> 1.19.2 BiomeTags verified directly against
         * data/minecraft/tags/worldgen/biome/is_*.json. Categories without an exact vanilla tag
         * (PLAINS, DESERT, SWAMP, ICY, MUSHROOM, UNDERGROUND, NONE, FOREST, MOUNTAIN) stay refused.
         */
        private val EXACT_BIOME_CATEGORY_TO_TAG = mapOf(
            "NETHER" to "IS_NETHER",
            "THEEND" to "IS_END",
            "OCEAN" to "IS_OCEAN",
            "RIVER" to "IS_RIVER",
            "BEACH" to "IS_BEACH",
            "MESA" to "IS_BADLANDS",
            "JUNGLE" to "IS_JUNGLE",
            "SAVANNA" to "IS_SAVANNA",
            "TAIGA" to "IS_TAIGA",
            "EXTREME_HILLS" to "IS_HILL",
        )

        private val COMMAND_REGISTRY_ACCESS_FACTORIES = mapOf(
            "net.minecraft.command.argument.BlockStateArgumentType" to "blockState",
            "net.minecraft.command.argument.BlockPredicateArgumentType" to "blockPredicate",
            "net.minecraft.command.argument.ItemStackArgumentType" to "itemStack",
            "net.minecraft.command.argument.ItemPredicateArgumentType" to "itemPredicate",
        )

        private val DIMENSION_TYPE_RECORD_ACCESSORS = mapOf(
            "getCoordinateScale" to "coordinateScale",
            "getEffects" to "effects",
            "getHeight" to "height",
            "getInfiniburnBlocks" to "infiniburn",
            "getLogicalHeight" to "logicalHeight",
            "getMinimumY" to "minY",
            "isBedWorking" to "bedWorks",
            "isNatural" to "natural",
            "isPiglinSafe" to "piglinSafe",
            "isRespawnAnchorWorking" to "respawnAnchorWorks",
            "isUltrawarm" to "ultrawarm",
        )

        private data class MethodRenameSpec(
            val ownerFqn: String,
            val oldName: String,
            val arity: Int,
            val newName: String,
            val isStatic: Boolean = false,
        )

        private val METHOD_RENAMES = listOf(
            MethodRenameSpec("net.minecraft.entity.Entity", "collides", 0, "canHit"),
            MethodRenameSpec("net.minecraft.entity.Entity", "getItemsHand", 0, "getHandItems"),
            MethodRenameSpec("net.minecraft.entity.Entity", "hasPassengerType", 1, "hasPassenger"),
            MethodRenameSpec("net.minecraft.entity.Entity", "getDefaultNetherPortalCooldown", 0, "getDefaultPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "hasNetherPortalCooldown", 0, "hasPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "resetNetherPortalCooldown", 0, "resetPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.Entity", "tickNetherPortal", 0, "tickPortal"),
            MethodRenameSpec("net.minecraft.entity.Entity", "tickNetherPortalCooldown", 0, "tickPortalCooldown"),
            MethodRenameSpec("net.minecraft.entity.LivingEntity", "applyEnchantmentsToDamage", 2, "modifyAppliedDamage"),
            MethodRenameSpec("net.minecraft.server.world.ServerWorld", "getStructureManager", 0, "getStructureTemplateManager"),
            MethodRenameSpec("net.minecraft.server.network.ServerPlayerEntity", "sendInitialChunkPackets", 2, "sendChunkPacket"),
            MethodRenameSpec("net.minecraft.server.command.CommandManager", "execute", 2, "executeWithPrefix"),
            MethodRenameSpec("net.minecraft.command.argument.ItemPredicateArgumentType", "getItemPredicate", 2, "getItemStackPredicate", isStatic = true),
            MethodRenameSpec("net.minecraft.tag.TagKey", "identifierCodec", 1, "codec", isStatic = true),
            MethodRenameSpec("net.minecraft.tag.TagKey", "stringCodec", 1, "unprefixedCodec", isStatic = true),
        )

        private const val FILTER_MESSAGE = "net.minecraft.server.filter.TextStream.Message"
        private const val FILTER_MESSAGE_REASON =
            "TextStream.Message was removed. The 1.19.2 filter returns a future of FilteredMessage and signed chat requires separate handling."

        private val NON_LOSSLESS_REMOVED_TYPES = mapOf(
            FILTER_MESSAGE to FILTER_MESSAGE_REASON,
            "net.minecraft.world.biome.Biome.Category" to "Biome.Category was removed in 1.19.2 with no lossless 1-to-1 enum equivalent (replaced by biome tags).",
            "net.minecraft.tag.Tag" to "net.minecraft.tag.Tag was removed in 1.19.2 tag-loading overhaul with no drop-in equivalent.",
            "net.minecraft.client.option.Option" to "net.minecraft.client.option.Option was replaced by SimpleOption in 1.19.2 with incompatible codec/widget semantics.",
            "net.minecraft.client.option.DoubleOption" to "DoubleOption was replaced by SimpleOption in 1.19.2 with incompatible codec/callback semantics.",
            "net.minecraft.client.option.CyclingOption" to "CyclingOption was replaced by SimpleOption in 1.19.2 with incompatible codec/callback semantics.",
            "net.minecraft.client.option.LogarithmicOption" to "LogarithmicOption was replaced by SimpleOption in 1.19.2 with incompatible semantics.",
            "net.minecraft.client.option.FullscreenOption" to "FullscreenOption was replaced by SimpleOption in 1.19.2.",
            "net.minecraft.network.packet.s2c.play.MobSpawnS2CPacket" to "MobSpawnS2CPacket was merged into EntitySpawnS2CPacket in 1.19.2 with different packet semantics.",
            "net.minecraft.network.packet.s2c.play.PaintingSpawnS2CPacket" to "PaintingSpawnS2CPacket was merged into EntitySpawnS2CPacket in 1.19.2.",
            "net.minecraft.network.packet.s2c.play.VibrationS2CPacket" to "VibrationS2CPacket was removed in 1.19.2.",
            "net.minecraft.world.gen.feature.StructureFeature" to "StructureFeature was replaced by the 1.19.2 Structure codec system; manual structure migration required.",
            "net.minecraft.world.gen.feature.ConfiguredStructureFeature" to "ConfiguredStructureFeature was replaced by the 1.19.2 Structure/StructureSet system; manual structure migration required.",
        )

        private val UNSUPPORTED_LEGACY_FABRIC_V0_TYPES = mapOf(
            "net.fabricmc.fabric.api.network.ClientSidePacketRegistry" to "Removed Fabric v0 networking API; migrate to fabric-networking-api-v1 ClientPlayNetworking.",
            "net.fabricmc.fabric.api.network.ServerSidePacketRegistry" to "Removed Fabric v0 networking API; migrate to fabric-networking-api-v1 ServerPlayNetworking.",
            "net.fabricmc.fabric.api.network.PacketConsumer" to "Removed Fabric v0 networking API.",
            "net.fabricmc.fabric.api.network.PacketContext" to "Removed Fabric v0 networking API.",
            "net.fabricmc.fabric.api.network.PacketRegistry" to "Removed Fabric v0 networking API.",
            "net.fabricmc.fabric.api.container.ContainerProviderRegistry" to "Removed Fabric v0 container API; migrate to fabric-screen-handler-api-v1.",
            "net.fabricmc.fabric.api.container.ContainerFactory" to "Removed Fabric v0 container API.",
            "net.fabricmc.fabric.api.client.screen.ScreenProviderRegistry" to "Removed Fabric v0 client screen API; migrate to ScreenRegistry / HandledScreens.",
            "net.fabricmc.fabric.api.client.screen.ContainerScreenFactory" to "Removed Fabric v0 client screen API.",
            "net.fabricmc.fabric.api.registry.CommandRegistry" to "Removed Fabric v0 CommandRegistry; migrate to fabric-command-api-v2.",
            "net.fabricmc.fabric.api.server.PlayerStream" to "Removed Fabric v0 PlayerStream; migrate to fabric-networking-api-v1 PlayerLookup.",
            "net.fabricmc.fabric.api.loot.v1.event.LootTableLoadingCallback" to "Removed Fabric Loot v1 callback; LootTableEvents v2 requires verified LootTable.Builder adaptation.",
        )

        private val V1_INSTANCE_RENDERER_REGISTRIES = mapOf(
            "net.fabricmc.fabric.api.client.rendereregistry.v1.EntityRendererRegistry" to "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry",
            "net.fabricmc.fabric.api.client.rendereregistry.v1.BlockEntityRendererRegistry" to "net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry",
        )

        private const val FAPI_CMD_V1 = "net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback"
        private const val FAPI_CMD_V2 = "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback"
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1182ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.18.2" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    private fun Fabric1182AstResolver.annotationType(ann: AnnotationExpr): String? =
        if ('.' in ann.nameAsString) ann.nameAsString else resolveUnqualifiedType(ann.nameAsString, ann)

    private fun NormalAnnotationExpr.member(name: String): Expression? =
        pairs.singleOrNull { it.nameAsString == name }?.value

    // Both layouts are legal. Only a complete capture follows the invocation operands.
    private data class Capture(val start: Int?)

    private fun captureLayout(
        resolver: Fabric1182AstResolver,
        handler: MethodDeclaration,
        annotation: NormalAnnotationExpr,
        source: BytecodeIndex,
        target: BytecodeIndex,
        old: BytecodeIndex.MethodSig,
        new: BytecodeIndex.MethodSig,
    ): Capture? {
        if (handler.isStatic != old.isStatic || handler.body.isEmpty) return null
        fun matches(offset: Int, types: List<String>): Boolean = types.indices.all { i ->
            val parameter = handler.parameters.getOrNull(offset + i) ?: return@all false
            val expected = Fabric1182AstResolver.descriptorToFqn(types[i]) ?: return@all false
            !parameter.isVarArgs && resolver.resolveTypeFqn(parameter.type)?.replace('$', '.') == expected
        }
        if (annotation.name.identifier == "Inject") {
            if (!handler.type.isVoidType) return null
            val callback = "org.spongepowered.asm.mixin.injection.callback." +
                if (old.returnType == "V") "CallbackInfo" else "CallbackInfoReturnable"
            fun callbackAt(index: Int) = handler.parameters.getOrNull(index)?.let {
                !it.isVarArgs && resolver.resolveTypeFqn(it.type) == callback
            } == true
            return when {
                matches(0, old.paramTypes) && callbackAt(old.paramTypes.size) -> Capture(0)
                callbackAt(0) -> Capture(null)
                else -> null
            }
        }
        val at = annotation.member("at") as? NormalAnnotationExpr ?: return null
        if (resolver.annotationType(at) != "org.spongepowered.asm.mixin.injection.At" ||
            (at.member("value") as? StringLiteralExpr)?.value != "INVOKE" ||
            at.pairs.any { it.nameAsString !in setOf("value", "target") }) return null
        val member = (at.member("target") as? StringLiteralExpr)?.value ?: return null
        val call = source.invocation(old, member) ?: return null
        if (call != target.invocation(new, member) || !matches(0, call.operands)) return null
        val result = Fabric1182AstResolver.descriptorToFqn(call.result) ?: return null
        if (resolver.resolveTypeFqn(handler.type)?.replace('$', '.') != result) return null
        val count = call.operands.size
        return when (handler.parameters.size) {
            count -> Capture(null)
            count + old.paramTypes.size -> if (matches(count, old.paramTypes)) Capture(count) else null
            else -> null
        }
    }

    override fun plan(projectDir: Path, edits: Fabric1182Edits): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1182ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1182ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSymbolSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                refusals.add(RuleRefusal("fabric.1182.text-component-factory", file,
                    res.problems.firstOrNull()?.location?.orElse(null)?.begin?.range?.orElse(null)?.begin?.line ?: 1,
                    "Failed to parse Java source (${res.problems.size} parser diagnostics)."))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1182AstResolver.collectProjectTypes(parsed)
        val sdkIdx = sdk.sourceIndex ?: sdk.targetIndex
        val targetIdx = sdk.targetIndex

        // Filter declarative class-renames table through target SDK verification when attached
        val activeClassRenames: Map<String, String> = Fabric1182Mappings.classRenames.filter { (_, target) ->
            targetIdx == null || targetIdx.hasClass(target) || target.startsWith("net.fabricmc.")
        }

        val modifiedFiles = linkedSetOf<Path>()
        val resolversByFile = linkedMapOf<Path, Fabric1182AstResolver>()

        for ((file, cu) in parsed) {
            var modified = false
            val resolver = Fabric1182AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSymbolSolver,
            )
            resolversByFile[file] = resolver

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                modified = true
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            fun typeScopeExpr(anchor: Node, targetFqn: String, wasQualified: Boolean): Expression {
                val simple = targetFqn.substringAfterLast('.')
                val pkg = targetFqn.substringBeforeLast('.')
                val hasImport = cu.imports.any {
                    !it.isStatic && (it.nameAsString == targetFqn || (it.isAsterisk && it.nameAsString == pkg))
                }
                val canShorten = !wasQualified && resolver.isSimpleNameSafeAt(
                    anchor,
                    simple,
                    targetFqn,
                    willImportTarget = true,
                    allowVarCollision = false,
                )
                return if (canShorten) {
                    if (!hasImport) ensureImport(cu, targetFqn)
                    NameExpr(simple)
                } else {
                    resolver.buildQualifiedExpr(targetFqn)
                }
            }

            fun textScopeExpr(anchor: Node, wasQualified: Boolean): Expression =
                typeScopeExpr(anchor, "net.minecraft.text.Text", wasQualified)

            // -----------------------------------------------------------------
            // 0b. Provably lossless 1-to-1 Biome.Category boolean predicates -> BiomeTags
            //     (runs before Section 1 refusal scan so non-lossless Biome.Category uses remain refused)
            // -----------------------------------------------------------------
            var migratedBiomeCategory = false
            for (bin in cu.findAll(BinaryExpr::class.java).toList()) {
                if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                fun extractGetCategoryEntry(e: Expression): Expression? {
                    val mc = e as? MethodCallExpr ?: return null
                    if (mc.nameAsString != "getCategory" || mc.arguments.size != 1) return null
                    val sc = mc.scope.orElse(null) ?: return null
                    if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.minecraft.world.biome.Biome") return null
                    return mc.arguments[0]
                }
                fun extractExactCategoryTag(e: Expression): String? {
                    val fa = e as? FieldAccessExpr ?: return null
                    if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != "net.minecraft.world.biome.Biome.Category") return null
                    return EXACT_BIOME_CATEGORY_TO_TAG[fa.nameAsString]
                }
                val (entryExpr, tagField) = extractGetCategoryEntry(bin.left)?.let { ent ->
                    extractExactCategoryTag(bin.right)?.let { tag -> ent to tag }
                } ?: extractGetCategoryEntry(bin.right)?.let { ent ->
                    extractExactCategoryTag(bin.left)?.let { tag -> ent to tag }
                } ?: continue
                val line = bin.begin.map { it.line }.orElse(1)
                val before = bin.toString()
                val tagsScope = typeScopeExpr(bin, "net.minecraft.tag.BiomeTags", false)
                val isInCall = MethodCallExpr(entryExpr.clone(), "isIn", NodeList(FieldAccessExpr(tagsScope, tagField)))
                val replacement: Expression = if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) {
                    UnaryExpr(isInCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                } else {
                    isInCall
                }
                bin.replace(replacement)
                migratedBiomeCategory = true
                mark(
                    "fabric.1182.biome.exact-category-tag",
                    line,
                    "Migrate exact 1-to-1 Biome.Category predicate to BiomeTags.$tagField",
                    before,
                    replacement.toString(),
                )
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "categories" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') != "net.fabricmc.fabric.api.biome.v1.BiomeSelectors") continue
                val fa = mc.arguments[0] as? FieldAccessExpr ?: continue
                if (resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != "net.minecraft.world.biome.Biome.Category") continue
                val tagField = EXACT_BIOME_CATEGORY_TO_TAG[fa.nameAsString] ?: continue
                val line = mc.begin.map { it.line }.orElse(1)
                val before = mc.toString()
                val tagsScope = typeScopeExpr(mc, "net.minecraft.tag.BiomeTags", false)
                mc.setName("tag")
                mc.setArguments(NodeList(FieldAccessExpr(tagsScope, tagField)))
                migratedBiomeCategory = true
                mark(
                    "fabric.1182.biome.exact-category-tag",
                    line,
                    "Migrate exact 1-to-1 BiomeSelectors.categories(Biome.Category.${fa.nameAsString}) to BiomeSelectors.tag(BiomeTags.$tagField)",
                    before,
                    mc.toString(),
                )
            }
            if (migratedBiomeCategory) {
                val stillUsesCategory = cu.findAll(ClassOrInterfaceType::class.java).any {
                    resolver.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.world.biome.Biome.Category"
                } || cu.findAll(FieldAccessExpr::class.java).any {
                    resolver.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "net.minecraft.world.biome.Biome.Category" ||
                        resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == "net.minecraft.world.biome.Biome.Category"
                } || cu.findAll(NameExpr::class.java).any {
                    it.nameAsString == "Category" && resolver.resolveStaticTypeExpr(it)?.replace('$', '.') == "net.minecraft.world.biome.Biome.Category"
                }
                if (!stillUsesCategory) {
                    for (imp in cu.imports.toList()) {
                        if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.world.biome.Biome.Category") {
                            imp.remove()
                            mark(
                                "fabric.1182.biome.exact-category-tag",
                                imp.begin.map { it.line }.orElse(1),
                                "Remove migrated import net.minecraft.world.biome.Biome.Category",
                                "net.minecraft.world.biome.Biome.Category",
                                "(removed)",
                            )
                        }
                    }
                }
            }

            // -----------------------------------------------------------------
            // 1. Explicit refusals for non-lossless 1.19.2 removals & removed Fabric v0 APIs
            // -----------------------------------------------------------------
            val emittedRefusalKeys = hashSetOf<String>()
            fun addUniqueRefusal(ruleId: String, line: Int, reason: String) {
                if (emittedRefusalKeys.add("$ruleId:$line:$reason")) {
                    refusals.add(RuleRefusal(ruleId, file, line.coerceAtLeast(1), reason))
                }
            }

            for (imp in cu.imports) {
                if (imp.isStatic && (imp.nameAsString == FILTER_MESSAGE || imp.nameAsString.startsWith("$FILTER_MESSAGE."))) {
                    addUniqueRefusal("fabric.1182.refusal.non-lossless", imp.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] $FILTER_MESSAGE: $FILTER_MESSAGE_REASON")
                }
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                NON_LOSSLESS_REMOVED_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1182.refusal.non-lossless", line, "[NON_LOSSLESS_FEATURE] $fqn: $msg")
                }
                UNSUPPORTED_LEGACY_FABRIC_V0_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1182.refusal.unsupported-loader-api", line, "[UNSUPPORTED_LOADER_API] $fqn: $msg")
                }
            }
            for (cit in cu.findAll(ClassOrInterfaceType::class.java)) {
                val p = cit.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === cit) continue
                val fqn = resolver.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
                val line = cit.begin.map { it.line }.orElse(1)
                NON_LOSSLESS_REMOVED_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1182.refusal.non-lossless", line, "[NON_LOSSLESS_FEATURE] $fqn: $msg")
                }
                UNSUPPORTED_LEGACY_FABRIC_V0_TYPES[fqn]?.let { msg ->
                    addUniqueRefusal("fabric.1182.refusal.unsupported-loader-api", line, "[UNSUPPORTED_LOADER_API] $fqn: $msg")
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null) ?: continue
                val staticScope = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                if (staticScope == FILTER_MESSAGE) {
                    addUniqueRefusal("fabric.1182.refusal.non-lossless", line,
                        "[NON_LOSSLESS_FEATURE] $FILTER_MESSAGE: $FILTER_MESSAGE_REASON")
                }
                if (mc.nameAsString == "getCategory" && mc.arguments.size == 1 && staticScope == "net.minecraft.world.biome.Biome") {
                    addUniqueRefusal(
                        "fabric.1182.refusal.non-lossless",
                        line,
                        "[NON_LOSSLESS_FEATURE] Biome.getCategory(...) was removed in 1.19.2; Biome.Category has no lossless 1-to-1 replacement."
                    )
                }
                if (mc.nameAsString == "categories" && staticScope == "net.fabricmc.fabric.api.biome.v1.BiomeSelectors") {
                    addUniqueRefusal(
                        "fabric.1182.refusal.non-lossless",
                        line,
                        "[NON_LOSSLESS_FEATURE] BiomeSelectors.categories(...) was removed in 1.19.2; migrate to BiomeSelectors.tag(...)."
                    )
                }
                if (mc.nameAsString == "hasEnderDragonFight" && mc.arguments.isEmpty()) {
                    val recv = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (recv == "net.minecraft.world.dimension.DimensionType") {
                        addUniqueRefusal(
                            "fabric.1182.refusal.non-lossless",
                            line,
                            "[NON_LOSSLESS_FEATURE] DimensionType#hasEnderDragonFight() was removed in 1.19.2."
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // 2. Text component rules (constructors, EMPTY, NbtText, shallowCopy, type migration, refusals)
            // -----------------------------------------------------------------
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (ext in td.extendedTypes) {
                    val fqn = resolver.resolveTypeFqn(ext)?.replace('$', '.') ?: continue
                    if (fqn in TEXT_SUBCLASSES_TO_MUTABLE || fqn == "net.minecraft.text.NbtText" || fqn.startsWith("net.minecraft.text.NbtText.")) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.text-component-type",
                                file,
                                ext.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Class '${td.nameAsString}' extends removed 1.18.2 Text class '$fqn'; MutableText is final/merged in 1.19.2 and cannot preserve subclassing."
                            )
                        )
                    }
                }
            }
            for (ioe in cu.findAll(InstanceOfExpr::class.java).toList()) {
                val fqn = resolver.resolveTypeFqn(ioe.type)?.replace('$', '.') ?: continue
                if (fqn !in TEXT_SUBCLASSES_TO_MUTABLE && fqn != "net.minecraft.text.NbtText" && !fqn.startsWith("net.minecraft.text.NbtText.")) continue
                val line = ioe.begin.map { it.line }.orElse(1)
                val targetContentFqn = TEXT_INSTANCEOF_TO_CONTENT[fqn]
                val exprType = resolver.resolveExprType(ioe.expression, sdkIdx)?.replace('$', '.')
                val isTextExpr = resolver.isSubtypeOf(exprType, "net.minecraft.text.Text", sdkIdx)
                if (targetContentFqn != null && ioe.pattern.isEmpty && isTextExpr) {
                    if (!resolver.isPureExpression(ioe.expression)) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.text.instanceof-content",
                                file,
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot duplicate non-pure expression '${ioe.expression}' in '$ioe' when migrating to Text#getContent() instanceof."
                            )
                        )
                    } else {
                        val before = ioe.toString()
                        val contentSimple = targetContentFqn.substringAfterLast('.')
                        val canShorten = resolver.isSimpleNameSafeAt(ioe, contentSimple, targetContentFqn, willImportTarget = true, allowVarCollision = true)
                        val contentType = if (canShorten) {
                            ensureImport(cu, targetContentFqn)
                            ClassOrInterfaceType(null, contentSimple)
                        } else {
                            resolver.buildQualifiedType(targetContentFqn)
                        }
                        val getContentCall = MethodCallExpr(ioe.expression.clone(), "getContent")
                        val contentCheck: Expression = if (fqn == "net.minecraft.text.LiteralText") {
                            val tcScope = typeScopeExpr(ioe, "net.minecraft.text.TextContent", false)
                            EnclosedExpr(
                                BinaryExpr(
                                    InstanceOfExpr(getContentCall.clone(), contentType),
                                    BinaryExpr(getContentCall, FieldAccessExpr(tcScope, "EMPTY"), BinaryExpr.Operator.EQUALS),
                                    BinaryExpr.Operator.OR,
                                )
                            )
                        } else {
                            InstanceOfExpr(getContentCall, contentType)
                        }
                        val notNull = BinaryExpr(ioe.expression.clone(), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS)
                        val replacement = EnclosedExpr(BinaryExpr(notNull, contentCheck, BinaryExpr.Operator.AND))
                        ioe.replace(replacement)
                        mark(
                            "fabric.1182.text.instanceof-content",
                            line,
                            "Migrate pure '$fqn' instanceof check to Text#getContent() instanceof $contentSimple",
                            before,
                            replacement.toString(),
                        )
                    }
                } else {
                    refusals.add(
                        RuleRefusal(
                            "fabric.1182.text-component-type",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] instanceof check against removed 1.18.2 Text class '$fqn' has no lossless equivalent after merging into MutableText."
                        )
                    )
                }
            }

            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val line = oce.begin.map { it.line }.orElse(1)
                if (fqn == "net.minecraft.text.NbtText" || fqn.startsWith("net.minecraft.text.NbtText.")) {
                    val dsFqn = NBT_TEXT_DATA_SOURCES[fqn]
                    if (dsFqn != null && oce.arguments.size == 4 && oce.anonymousClassBody.isEmpty) {
                        val before = oce.toString()
                        val rawPath = oce.arguments[0].clone()
                        val interpret = oce.arguments[1].clone()
                        val targetArg = oce.arguments[2].clone()
                        val sep = oce.arguments[3].clone()
                        val dsSimple = dsFqn.substringAfterLast('.')
                        val canShortenDs = resolver.isSimpleNameSafeAt(oce, dsSimple, dsFqn, willImportTarget = true, allowVarCollision = true)
                        val dsType = if (canShortenDs) {
                            ensureImport(cu, dsFqn)
                            ClassOrInterfaceType(null, dsSimple)
                        } else {
                            resolver.buildQualifiedType(dsFqn)
                        }
                        val dsCtor = ObjectCreationExpr(null, dsType, NodeList(targetArg))
                        val scope = textScopeExpr(oce, oce.type.scope.isPresent)
                        val call = MethodCallExpr(scope, "nbt", NodeList(rawPath, interpret, sep, dsCtor))
                        oce.replace(call)
                        mark(
                            "fabric.1182.text-component-factory",
                            line,
                            "Migrate 4-arg $fqn constructor to Text.nbt(..., new $dsSimple(...))",
                            before,
                            call.toString(),
                        )
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.text-component-factory",
                                file,
                                line,
                                "[NON_LOSSLESS_FEATURE] NbtText constructor '$oce' requires verified NbtDataSource overload matching in 1.19.2."
                            )
                        )
                    }
                    continue
                }
                val factory = TEXT_CTOR_FACTORIES[fqn] ?: continue
                if (oce.anonymousClassBody.isPresent) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.1182.text-component-factory",
                            file,
                            line,
                            "[NON_LOSSLESS_FEATURE] Anonymous subclass of '$fqn' cannot be rewritten to Text.$factory(...)."
                        )
                    )
                    continue
                }
                val before = oce.toString()
                val scope = textScopeExpr(oce, oce.type.scope.isPresent)
                val call = MethodCallExpr(scope, factory, NodeList(oce.arguments.map { it.clone() }))
                oce.replace(call)
                mark(
                    "fabric.1182.text-component-factory",
                    line,
                    "Replace new ${fqn.substringAfterLast('.')}(...) with Text.$factory(...)",
                    before,
                    call.toString(),
                )
            }

            // LiteralText.EMPTY -> Text.empty()
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "EMPTY") continue
                val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn != "net.minecraft.text.LiteralText") continue
                val before = fa.toString()
                val scope = textScopeExpr(fa, fa.scope is FieldAccessExpr)
                val call = MethodCallExpr(scope, "empty")
                fa.replace(call)
                mark(
                    "fabric.1182.text-empty",
                    fa.begin.map { it.line }.orElse(1),
                    "Replace LiteralText.EMPTY with Text.empty()",
                    before,
                    call.toString(),
                )
            }

            // Text#shallowCopy() -> Text#copyContentOnly()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "shallowCopy" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                if (resolver.isSubtypeOf(scType, "net.minecraft.text.Text", sdkIdx)) {
                    val before = mc.toString()
                    mc.setName("copyContentOnly")
                    mark(
                        "fabric.1182.text.shallow-copy",
                        mc.begin.map { it.line }.orElse(1),
                        "Rename Text#shallowCopy() to copyContentOnly()",
                        before,
                        mc.toString(),
                    )
                }
            }

            // -----------------------------------------------------------------
            // 3. DimensionType record accessors (1.19.2 converted DimensionType to a Java record)
            // -----------------------------------------------------------------
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.isNotEmpty()) continue
                val newName = DIMENSION_TYPE_RECORD_ACCESSORS[mc.nameAsString] ?: continue
                val sc = mc.scope.orElse(null) ?: continue
                val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                if (scType == "net.minecraft.world.dimension.DimensionType") {
                    if (targetIdx == null || targetIdx.hasMethod("net.minecraft.world.dimension.DimensionType", newName)) {
                        val before = mc.toString()
                        mc.setName(newName)
                        mark(
                            "fabric.1182.dimension.record-accessors",
                            mc.begin.map { it.line }.orElse(1),
                            "Migrate DimensionType accessor ${before.substringAfterLast('.')} to record accessor $newName()",
                            before,
                            mc.toString(),
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // 4. PlayerEntity / AbstractClientPlayerEntity / ServerPlayerEntity trailing @Nullable PlayerPublicKey
            // -----------------------------------------------------------------
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val directSupers = cls.extendedTypes.mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                val expectedArity = when {
                    "net.minecraft.entity.player.PlayerEntity" in directSupers -> 4
                    "net.minecraft.client.network.AbstractClientPlayerEntity" in directSupers -> 2
                    "net.minecraft.server.network.ServerPlayerEntity" in directSupers -> 3
                    else -> null
                } ?: continue
                for (ctor in cls.constructors) {
                    val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (superCall.isThis || superCall.arguments.size != expectedArity) continue
                    val before = superCall.toString()
                    superCall.addArgument(NullLiteralExpr())
                    mark(
                        "fabric.1182.player.public-key-ctor",
                        superCall.begin.map { it.line }.orElse(1),
                        "Pass trailing null PlayerPublicKey to ${directSupers.first().substringAfterLast('.')} super constructor",
                        before,
                        superCall.toString(),
                    )
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val expectedArity = when (fqn) {
                    "net.minecraft.server.network.ServerPlayerEntity" -> 3
                    "net.minecraft.client.network.AbstractClientPlayerEntity" -> 2
                    "net.minecraft.entity.player.PlayerEntity" -> 4
                    else -> null
                } ?: continue
                if (oce.arguments.size == expectedArity) {
                    val before = oce.toString()
                    oce.addArgument(NullLiteralExpr())
                    mark(
                        "fabric.1182.player.public-key-ctor",
                        oce.begin.map { it.line }.orElse(1),
                        "Pass trailing null PlayerPublicKey to $fqn constructor",
                        before,
                        oce.toString(),
                    )
                }
            }

            // -----------------------------------------------------------------
            // 4b. World 7-arg -> 8-arg super(...) constructor (int maxChainedNeighborUpdates)
            // -----------------------------------------------------------------
            val worldCtorChanged = targetIdx == null ||
                (targetIdx.findConstructorsByArity("net.minecraft.world.World", 7).isEmpty() &&
                    targetIdx.findConstructorsByArity("net.minecraft.world.World", 8).isNotEmpty())
            if (worldCtorChanged) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val directSupers = cls.extendedTypes.mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    if ("net.minecraft.world.World" !in directSupers) continue
                    val isMixin = cls.annotations.any { ann ->
                        val resolved = resolver.resolveUnqualifiedType(ann.nameAsString, ann)?.replace('$', '.')
                        resolved == "org.spongepowered.asm.mixin.Mixin" || ann.nameAsString == "Mixin" || ann.nameAsString == "org.spongepowered.asm.mixin.Mixin"
                    }
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (superCall.isThis || superCall.arguments.size != 7) continue
                        val line = superCall.begin.map { it.line }.orElse(1)
                        if (isMixin) {
                            val existingParamNames = ctor.parameters.map { it.nameAsString }.toSet()
                            val paramName = if ("maxChainedNeighborUpdates" !in existingParamNames) {
                                "maxChainedNeighborUpdates"
                            } else {
                                "_mpMaxChainedNeighborUpdates"
                            }
                            val before = superCall.toString()
                            ctor.addParameter("int", paramName)
                            superCall.addArgument(NameExpr(paramName))
                            mark(
                                "fabric.1182.world.mixin-super-ctor",
                                line,
                                "Add trailing int $paramName parameter to @Mixin World subclass constructor",
                                before,
                                superCall.toString(),
                            )
                        } else {
                            addUniqueRefusal(
                                "fabric.1182.world.mixin-super-ctor",
                                line,
                                "[NON_LOSSLESS_FEATURE] net.minecraft.world.World constructor gained 8th parameter 'int maxChainedNeighborUpdates' in 1.19.2; non-Mixin subclass '${cls.nameAsString}' must supply explicit value."
                            )
                        }
                    }
                }
            }

            // -----------------------------------------------------------------
            // 4c. BlockArgumentParser 1.18.2 ctor -> 1.19.2 static BlockArgumentParser.block(...)
            // -----------------------------------------------------------------
            val bapApiChanged = targetIdx == null ||
                (targetIdx.findConstructorsByArity("net.minecraft.command.argument.BlockArgumentParser", 2).isEmpty() &&
                    targetIdx.findMethodsByArity("net.minecraft.command.argument.BlockArgumentParser", "block", 3).isNotEmpty())
            if (bapApiChanged) {
                val bapAccessors = mapOf(
                    "getBlockState" to "blockState",
                    "getBlockProperties" to "properties",
                    "getNbtData" to "nbt",
                )
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    if (fqn != "net.minecraft.command.argument.BlockArgumentParser") continue
                    val line = oce.begin.map { it.line }.orElse(1)
                    val parseCall = oce.parentNode.orElse(null) as? MethodCallExpr
                    val accessorCall = parseCall?.parentNode?.orElse(null) as? MethodCallExpr
                    val allowTagFalse = oce.arguments.size == 2 && (oce.arguments[1] as? BooleanLiteralExpr)?.value == false
                    val newAccessor = if (
                        allowTagFalse &&
                        oce.anonymousClassBody.isEmpty &&
                        parseCall != null &&
                        parseCall.scope.orElse(null) === oce &&
                        parseCall.nameAsString == "parse" &&
                        parseCall.arguments.size == 1 &&
                        accessorCall != null &&
                        accessorCall.scope.orElse(null) === parseCall &&
                        accessorCall.arguments.isEmpty()
                    ) {
                        bapAccessors[accessorCall.nameAsString]
                    } else {
                        null
                    }
                    if (newAccessor != null && accessorCall != null) {
                        val before = accessorCall.toString()
                        val bapScope = typeScopeExpr(accessorCall, "net.minecraft.command.argument.BlockArgumentParser", oce.type.scope.isPresent)
                        val regScope = typeScopeExpr(accessorCall, "net.minecraft.util.registry.Registry", false)
                        val regBlockExpr = FieldAccessExpr(regScope, "BLOCK")
                        val blockCall = MethodCallExpr(
                            bapScope,
                            "block",
                            NodeList(regBlockExpr, oce.arguments[0].clone(), parseCall.arguments[0].clone()),
                        )
                        val replacement = MethodCallExpr(blockCall, newAccessor)
                        accessorCall.replace(replacement)
                        mark(
                            "fabric.1182.command.block-argument-parser",
                            line,
                            "Migrate new BlockArgumentParser(reader, false).parse(allowNbt).${accessorCall.nameAsString}() to BlockArgumentParser.block(Registry.BLOCK, reader, allowNbt).$newAccessor()",
                            before,
                            replacement.toString(),
                        )
                    } else {
                        addUniqueRefusal(
                            "fabric.1182.command.block-argument-parser",
                            line,
                            "[NON_LOSSLESS_FEATURE] 1.18.2 BlockArgumentParser constructor/instance API '$oce' was replaced by static BlockArgumentParser.block/blockOrTag in 1.19.2."
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // 4d. @Mixin @Inject/@Redirect handlers targeting 1.18.2 methods that dropped a parameter in 1.19.2
            //     (e.g. WorldRenderer#processWorldEvent(PlayerEntity, int, BlockPos, int) -> (int, BlockPos, int))
            // -----------------------------------------------------------------
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixinAnn = cls.annotations.singleOrNull {
                    resolver.annotationType(it) == "org.spongepowered.asm.mixin.Mixin"
                } ?: continue
                val targetClasses = mutableListOf<String>()
                fun collectClassExprs(expr: Expression) {
                    when (expr) {
                        is ClassExpr -> resolver.resolveTypeFqn(expr.type)?.replace('$', '.')?.let { targetClasses.add(it) }
                        is ArrayInitializerExpr -> expr.values.forEach(::collectClassExprs)
                    }
                }
                when (mixinAnn) {
                    is SingleMemberAnnotationExpr -> collectClassExprs(mixinAnn.memberValue)
                    is NormalAnnotationExpr -> mixinAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let(::collectClassExprs)
                }
                if (targetClasses.size != 1) continue
                val targetClassFqn = targetClasses.single()

                for (md in cls.methods) {
                    val handlerAnn = md.annotations.singleOrNull {
                        resolver.annotationType(it) in setOf(
                            "org.spongepowered.asm.mixin.injection.Inject",
                            "org.spongepowered.asm.mixin.injection.Redirect",
                        )
                    } as? NormalAnnotationExpr ?: continue
                    val methodLit = when (val methods = handlerAnn.member("method")) {
                        is StringLiteralExpr -> methods
                        is ArrayInitializerExpr -> methods.values.singleOrNull() as? StringLiteralExpr
                        else -> null
                    } ?: continue
                    val raw = methodLit.value
                    val methodName = raw.substringBefore('(')
                    val explicitDesc = raw.substring(methodName.length).takeIf { it.isNotEmpty() }
                    val line = md.begin.map { it.line }.orElse(1)
                    val rule = "fabric.1182.mixin.dropped-target-param"
                    fun reject(reason: String) = addUniqueRefusal(rule, line,
                        "[NON_LOSSLESS_FEATURE] Cannot migrate '${md.nameAsString}' for $targetClassFqn#$raw: $reason")
                    val worldEvent = targetClassFqn == "net.minecraft.client.render.WorldRenderer" &&
                        methodName == "processWorldEvent"
                    // sdkIdx can be the target for unrelated type lookups. Never use it as evidence of the old ABI.
                    val source = sdk.sourceIndex
                    if (source == null || targetIdx == null) {
                        if (worldEvent || explicitDesc != null) reject("paired SDK signatures are required")
                        continue
                    }
                    val oldMethods = source.findAllMethodSigs(targetClassFqn, methodName)
                    val newMethods = targetIdx.findAllMethodSigs(targetClassFqn, methodName)
                    val old = oldMethods.singleOrNull { explicitDesc == null || it.descriptor == explicitDesc }
                    if (old != null && newMethods.any { it.descriptor == old.descriptor }) continue
                    // Other signature changes belong to their own rules.
                    if (!worldEvent && oldMethods.none { from ->
                        newMethods.any { to -> from.paramTypes.size == to.paramTypes.size + 1 }
                    }) continue
                    val new = newMethods.singleOrNull()
                    if (old == null || new == null || old.isStatic != new.isStatic || old.returnType != new.returnType ||
                        old.owner != new.owner || old.paramTypes.size != new.paramTypes.size + 1
                    ) {
                        reject("no unique source and destination signature for a single parameter removal")
                        continue
                    }
                    val drop = old.paramTypes.indices.singleOrNull { index ->
                        old.paramTypes.filterIndexed { i, _ -> i != index } == new.paramTypes
                    }
                    val capture = captureLayout(resolver, md, handlerAnn, source, targetIdx, old, new)
                    if (drop == null || capture == null) {
                        reject("unproven instruction, operands or enclosing parameter layout")
                        continue
                    }
                    if (capture.start == null && explicitDesc == null) continue
                    val droppedParam = capture.start?.let { md.parameters[it + drop] }
                    if (droppedParam != null && md.body.get().findAll(NameExpr::class.java).any {
                        it.nameAsString == droppedParam.nameAsString
                    }) {
                        reject("uses removed parameter '${droppedParam.nameAsString}'")
                        continue
                    }
                    val before = "$raw ${md.declarationAsString}"
                    if (droppedParam != null) {
                        check(droppedParam.remove())
                        val droppedType = Fabric1182AstResolver.descriptorToFqn(old.paramTypes[drop])
                        val simple = droppedType?.substringAfterLast('.')
                        if (cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple } &&
                            cu.findAll(NameExpr::class.java).none { it.nameAsString == simple }) {
                            cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == droppedType }
                                .toList().forEach { it.remove() }
                        }
                    }
                    if (explicitDesc != null) methodLit.setString("$methodName${new.descriptor}")
                    mark(rule, line, "Update verified Mixin selector and captures for $targetClassFqn#$methodName",
                        before, "${methodLit.value} ${md.declarationAsString}")
                }
            }

            // -----------------------------------------------------------------
            // 5. Chat & Messaging APIs (sendSystemMessage, sendMessage with MessageType, ClientPlayerEntity.sendChatMessage, ChatHud)
            // -----------------------------------------------------------------
            var migratedMessageType = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null)
                val scType = sc?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                    ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                        resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                    }

                // Entity#sendSystemMessage(Text, UUID) -> Entity#sendMessage(Text)
                if (mc.nameAsString == "sendSystemMessage" && mc.arguments.size == 2 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.entity.Entity", sdkIdx)
                ) {
                    val uuidArg = mc.arguments[1]
                    if (!resolver.isPureUuidExpression(uuidArg, sdkIdx)) {
                        addUniqueRefusal(
                            "fabric.1182.chat.send-system-message",
                            line,
                            "[EVALUATION_ORDER_UNSAFE] Cannot drop non-pure UUID expression '$uuidArg' in Entity#sendSystemMessage(Text, UUID)."
                        )
                        continue
                    }
                    val before = mc.toString()
                    mc.setName("sendMessage")
                    mc.setArguments(NodeList(mc.arguments[0].clone()))
                    mark(
                        "fabric.1182.chat.send-system-message",
                        line,
                        "Migrate Entity#sendSystemMessage(Text, UUID) to Entity#sendMessage(Text)",
                        before,
                        mc.toString(),
                    )
                    continue
                }

                // PlayerManager#broadcast(Text, [Function,] MessageType, UUID) -> broadcast(Text, [Function,] boolean overlay)
                if (mc.nameAsString == "broadcast" && (mc.arguments.size == 3 || mc.arguments.size == 4) &&
                    resolver.isSubtypeOf(scType, "net.minecraft.server.PlayerManager", sdkIdx)
                ) {
                    val typeIdx = mc.arguments.size - 2
                    val uuidIdx = mc.arguments.size - 1
                    val typeArg = mc.arguments[typeIdx]
                    val uuidArg = mc.arguments[uuidIdx]
                    val msgTypeConst = (typeArg as? FieldAccessExpr)?.let { fa ->
                        val s = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                        if (s == "net.minecraft.network.MessageType") fa.nameAsString else null
                    }
                    if (msgTypeConst !in setOf("GAME_INFO", "SYSTEM", "CHAT")) {
                        addUniqueRefusal(
                            "fabric.1182.chat.player-manager-broadcast",
                            line,
                            "[NON_LOSSLESS_FEATURE] PlayerManager#broadcast with dynamic MessageType '$typeArg' requires verified 1.19.2 overlay/chat mapping."
                        )
                        continue
                    }
                    if (!resolver.isPureUuidExpression(uuidArg, sdkIdx)) {
                        addUniqueRefusal(
                            "fabric.1182.chat.player-manager-broadcast",
                            line,
                            "[EVALUATION_ORDER_UNSAFE] Cannot drop non-pure UUID expression '$uuidArg' in PlayerManager#broadcast."
                        )
                        continue
                    }
                    val overlayBool = if (msgTypeConst == "GAME_INFO") "true" else "false"
                    val before = mc.toString()
                    val newArgs = NodeList<Expression>()
                    for (i in 0 until typeIdx) newArgs.add(mc.arguments[i].clone())
                    newArgs.add(StaticJavaParser.parseExpression(overlayBool))
                    mc.setArguments(newArgs)
                    migratedMessageType = true
                    mark(
                        "fabric.1182.chat.player-manager-broadcast",
                        line,
                        "Migrate PlayerManager#broadcast(..., MessageType.$msgTypeConst, UUID) to broadcast(..., $overlayBool)",
                        before,
                        mc.toString(),
                    )
                    continue
                }

                // ServerPlayerEntity#sendMessage(Text, MessageType, UUID) -> sendMessage(Text, boolean)
                if (mc.nameAsString == "sendMessage" && mc.arguments.size == 3 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.server.network.ServerPlayerEntity", sdkIdx)
                ) {
                    val typeArg = mc.arguments[1]
                    val uuidArg = mc.arguments[2]
                    val msgTypeConst = (typeArg as? FieldAccessExpr)?.let { fa ->
                        val s = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                        if (s == "net.minecraft.network.MessageType") fa.nameAsString else null
                    }
                    if (msgTypeConst != "GAME_INFO" && msgTypeConst != "SYSTEM") {
                        addUniqueRefusal(
                            "fabric.1182.chat.send-system-message",
                            line,
                            "[NON_LOSSLESS_FEATURE] ServerPlayerEntity#sendMessage(Text, MessageType, UUID) with '$typeArg' requires 1.19.2 signed chat migration."
                        )
                        continue
                    }
                    if (!resolver.isPureUuidExpression(uuidArg, sdkIdx)) {
                        addUniqueRefusal(
                            "fabric.1182.chat.send-system-message",
                            line,
                            "[EVALUATION_ORDER_UNSAFE] Cannot drop non-pure UUID expression '$uuidArg' in ServerPlayerEntity#sendMessage."
                        )
                        continue
                    }
                    val overlayBool = if (msgTypeConst == "GAME_INFO") "true" else "false"
                    val before = mc.toString()
                    mc.setArguments(NodeList(mc.arguments[0].clone(), StaticJavaParser.parseExpression(overlayBool)))
                    migratedMessageType = true
                    mark(
                        "fabric.1182.chat.send-system-message",
                        line,
                        "Migrate ServerPlayerEntity#sendMessage(Text, MessageType.$msgTypeConst, UUID) to sendMessage(Text, $overlayBool)",
                        before,
                        mc.toString(),
                    )
                    continue
                }

                // ClientPlayerEntity#sendChatMessage(String) -> sendChatMessage(String, null) or sendCommand(...)
                if (mc.nameAsString == "sendChatMessage" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.client.network.ClientPlayerEntity", sdkIdx)
                ) {
                    val arg0 = mc.arguments[0]
                    val before = mc.toString()
                    if (arg0 is StringLiteralExpr && arg0.asString().startsWith("/")) {
                        mc.setName("sendCommand")
                        mc.setArguments(NodeList(StringLiteralExpr(arg0.asString().removePrefix("/"))))
                        mark(
                            "fabric.1182.chat.client-send-chat",
                            line,
                            "Migrate ClientPlayerEntity#sendChatMessage(\"/...\") to sendCommand(\"...\")",
                            before,
                            mc.toString(),
                        )
                    } else {
                        mc.addArgument(NullLiteralExpr())
                        mark(
                            "fabric.1182.chat.client-send-chat",
                            line,
                            "Pass trailing null preview Text to ClientPlayerEntity#sendChatMessage(String, Text)",
                            before,
                            mc.toString(),
                        )
                    }
                    continue
                }

                // ChatHud#getText(double, double) -> getTextStyleAt(double, double), queueMessage(Text) -> addMessage(Text)
                if (resolver.isSubtypeOf(scType, "net.minecraft.client.gui.hud.ChatHud", sdkIdx)) {
                    if (mc.nameAsString == "getText" && mc.arguments.size == 2) {
                        val before = mc.toString()
                        mc.setName("getTextStyleAt")
                        mark("fabric.1182.chat.hud-api", line, "Rename ChatHud#getText to getTextStyleAt", before, mc.toString())
                    } else if (mc.nameAsString == "queueMessage" && mc.arguments.size == 1) {
                        val before = mc.toString()
                        mc.setName("addMessage")
                        mark("fabric.1182.chat.hud-api", line, "Rename ChatHud#queueMessage to addMessage", before, mc.toString())
                    }
                }
            }
            if (migratedMessageType &&
                cu.findAll(NameExpr::class.java).none { it.nameAsString == "MessageType" } &&
                cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "MessageType" }
            ) {
                cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.network.MessageType" }.forEach { it.remove() }
            }

            // -----------------------------------------------------------------
            // 6. ResourceManager / ResourceFactory 1.19.2 Optional<Resource> & Map<Identifier, Resource>
            // -----------------------------------------------------------------
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null) ?: continue
                val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')

                // rm.containsResource(id) -> rm.getResource(id).isPresent()
                if (mc.nameAsString == "containsResource" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.resource.ResourceManager", sdkIdx)
                ) {
                    val before = mc.toString()
                    val getRes = MethodCallExpr(sc.clone(), "getResource", NodeList(mc.arguments[0].clone()))
                    val rep = MethodCallExpr(getRes, "isPresent")
                    mc.replace(rep)
                    mark("fabric.1182.resource.manager-api", line, "Migrate ResourceManager#containsResource to getResource(...).isPresent()", before, rep.toString())
                    continue
                }

                // rm.getResource(id).getInputStream() -> rm.getResourceOrThrow(id).getInputStream()
                if (mc.nameAsString == "getInputStream" && mc.arguments.isEmpty() && sc is MethodCallExpr &&
                    sc.nameAsString == "getResource" && sc.arguments.size == 1
                ) {
                    val rmScope = sc.scope.orElse(null)
                    val rmType = rmScope?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                    if (resolver.isSubtypeOf(rmType, "net.minecraft.resource.ResourceFactory", sdkIdx)) {
                        val before = mc.toString()
                        sc.setName("getResourceOrThrow")
                        mark("fabric.1182.resource.manager-api", line, "Migrate ResourceFactory#getResource().getInputStream() to getResourceOrThrow().getInputStream()", before, mc.toString())
                        continue
                    }
                }

                // Resource res = rm.getResource(id) -> rm.getResourceOrThrow(id)
                if (mc.nameAsString == "getResource" && mc.arguments.size == 1 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.resource.ResourceFactory", sdkIdx)
                ) {
                    val parent = mc.parentNode.orElse(null)
                    if (parent is VariableDeclarator && resolver.resolveTypeFqn(parent.type)?.replace('$', '.') == "net.minecraft.resource.Resource") {
                        val before = mc.toString()
                        mc.setName("getResourceOrThrow")
                        mark("fabric.1182.resource.manager-api", line, "Migrate Resource assignment from getResource to getResourceOrThrow", before, mc.toString())
                        continue
                    }
                }

                // rm.findResources(prefix, path -> ...) -> adapt lambda param to Identifier#getPath() & add .keySet() for Collection/ForEach
                if (mc.nameAsString == "findResources" && mc.arguments.size == 2 &&
                    resolver.isSubtypeOf(scType, "net.minecraft.resource.ResourceManager", sdkIdx)
                ) {
                    val pred = mc.arguments[1] as? LambdaExpr
                    if (pred != null && pred.parameters.size == 1) {
                        val pName = pred.parameters[0].nameAsString
                        val stringMethods = setOf("endsWith", "startsWith", "contains", "equals", "equalsIgnoreCase", "matches", "indexOf", "lastIndexOf")
                        for (inner in pred.body.findAll(MethodCallExpr::class.java).toList()) {
                            val isc = inner.scope.orElse(null) as? NameExpr ?: continue
                            if (isc.nameAsString == pName && inner.nameAsString in stringMethods && !resolver.isVariableShadowedBetween(pred, inner, pName)) {
                                val before = inner.toString()
                                inner.setScope(MethodCallExpr(NameExpr(pName), "getPath"))
                                mark("fabric.1182.resource.manager-api", inner.begin.map { it.line }.orElse(line), "Adapt ResourceManager#findResources predicate parameter from String to Identifier#getPath()", before, inner.toString())
                            }
                        }
                    }
                    val parent = mc.parentNode.orElse(null)
                    val expectsCollection = (parent is ForEachStmt && parent.iterable === mc) ||
                        (parent is VariableDeclarator && parent.typeAsString.substringBefore('<').let {
                            it in setOf("Collection", "java.util.Collection", "Set", "java.util.Set")
                        })
                    if (expectsCollection) {
                        val before = mc.toString()
                        val rep = MethodCallExpr(mc.clone(), "keySet")
                        mc.replace(rep)
                        mark("fabric.1182.resource.manager-api", line, "Append .keySet() to ResourceManager#findResources for Identifier iteration", before, rep.toString())
                    }
                }
            }

            // -----------------------------------------------------------------
            // 7. Fabric API v1 -> v2 (CommandRegistrationCallback, EntityRendererRegistry/BlockEntityRendererRegistry.INSTANCE, Transfer API)
            // -----------------------------------------------------------------
            var migratedCommandV1 = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null) ?: continue

                // CommandRegistrationCallback.EVENT.register(...)
                if (mc.nameAsString == "register" && mc.arguments.size == 1 && sc is FieldAccessExpr && sc.nameAsString == "EVENT") {
                    val cbType = resolver.resolveStaticTypeExpr(sc.scope)?.replace('$', '.')
                    if (cbType == FAPI_CMD_V1) {
                        val arg = mc.arguments[0]
                        when (arg) {
                            is LambdaExpr -> {
                                if (arg.parameters.size == 2) {
                                    val before = arg.toString()
                                    val dispParam = arg.parameters[0].clone()
                                    val dedName = arg.parameters[1].nameAsString
                                    val regAccessName = if (dedName == "registryAccess") "_mpRegistryAccess" else "registryAccess"
                                    val envName = if (dedName == "environment") "_mpEnvironment" else "environment"
                                    val newParams = NodeList(
                                        dispParam,
                                        Parameter(UnknownType(), regAccessName),
                                        Parameter(UnknownType(), envName),
                                    )
                                    // Rewrite references to `dedicated` inside lambda body to `environment.dedicated`
                                    for (ne in arg.body.findAll(NameExpr::class.java).toList()) {
                                        if (ne.nameAsString != dedName) continue
                                        if (resolver.isVariableShadowedBetween(arg, ne, dedName)) continue
                                        ne.replace(FieldAccessExpr(NameExpr(envName), "dedicated"))
                                    }
                                    arg.setParameters(newParams)
                                    migratedCommandV1 = true
                                    if (sc.scope is FieldAccessExpr) {
                                        sc.setScope(resolver.buildQualifiedExpr(FAPI_CMD_V2))
                                    }
                                    mark(
                                        "fabric.1182.fapi.command-v2",
                                        line,
                                        "Migrate Fabric CommandRegistrationCallback v1 lambda to v2 (dispatcher, registryAccess, environment)",
                                        before,
                                        arg.toString(),
                                    )
                                }
                            }
                            is MethodReferenceExpr -> {
                                val before = arg.toString()
                                val targetCall = MethodCallExpr(
                                    arg.scope.clone(),
                                    arg.identifier,
                                    NodeList(NameExpr("dispatcher"), FieldAccessExpr(NameExpr("environment"), "dedicated")),
                                )
                                val wrapped = LambdaExpr(
                                    NodeList(
                                        Parameter(UnknownType(), "dispatcher"),
                                        Parameter(UnknownType(), "registryAccess"),
                                        Parameter(UnknownType(), "environment"),
                                    ),
                                    targetCall,
                                ).setEnclosingParameters(true)
                                arg.replace(wrapped)
                                migratedCommandV1 = true
                                if (sc.scope is FieldAccessExpr) {
                                    sc.setScope(resolver.buildQualifiedExpr(FAPI_CMD_V2))
                                }
                                mark(
                                    "fabric.1182.fapi.command-v2",
                                    line,
                                    "Adapt Fabric CommandRegistrationCallback v1 method reference to v2",
                                    before,
                                    wrapped.toString(),
                                )
                            }
                        }
                    }
                }

                // EntityRendererRegistry.INSTANCE.register(...) / BlockEntityRendererRegistry.INSTANCE.register(...) -> rendering.v1.*.register(...)
                if (mc.nameAsString == "register" && sc is FieldAccessExpr && sc.nameAsString == "INSTANCE") {
                    val ownerFqn = resolver.resolveStaticTypeExpr(sc.scope)?.replace('$', '.')
                    val newOwnerFqn = ownerFqn?.let { V1_INSTANCE_RENDERER_REGISTRIES[it] }
                    if (newOwnerFqn != null) {
                        val before = mc.toString()
                        val wasQualified = sc.scope is FieldAccessExpr
                        val simple = newOwnerFqn.substringAfterLast('.')
                        val hadOldImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == ownerFqn }
                        val canShorten = !wasQualified &&
                            !resolver.isSimpleNameInVariableScope(mc, simple) &&
                            cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).none { it.nameAsString == simple } &&
                            cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString != ownerFqn && it.nameAsString != newOwnerFqn && it.nameAsString.substringAfterLast('.') == simple }
                        if (hadOldImport && canShorten) {
                            cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == ownerFqn }.forEach { it.setName(newOwnerFqn) }
                            mc.setScope(NameExpr(simple))
                        } else if (canShorten) {
                            ensureImport(cu, newOwnerFqn)
                            mc.setScope(NameExpr(simple))
                        } else {
                            cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == ownerFqn }.forEach { it.remove() }
                            mc.setScope(resolver.buildQualifiedExpr(newOwnerFqn))
                        }
                        mark(
                            "fabric.1182.fapi.renderer-v1-static",
                            line,
                            "Migrate $simple.INSTANCE.register(...) to rendering.v1 static register(...)",
                            before,
                            mc.toString(),
                        )
                    }
                }

                // Transfer API v1: Storage#iterator(tx) -> iterator(), StorageUtil.calculateComparatorOutput(s, tx) -> (s)
                if (mc.nameAsString == "iterator" && mc.arguments.size == 1) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.fabricmc.fabric.api.transfer.v1.storage.Storage", sdkIdx)) {
                        val txArg = mc.arguments[0]
                        if (!resolver.isPureExpression(txArg)) {
                            addUniqueRefusal(
                                "fabric.1182.fapi.transfer-v1",
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot drop non-pure TransactionContext '$txArg' in Storage#iterator(tx)."
                            )
                        } else {
                            val before = mc.toString()
                            mc.setArguments(NodeList())
                            mark("fabric.1182.fapi.transfer-v1", line, "Migrate Storage#iterator(TransactionContext) to iterator()", before, mc.toString())
                        }
                    }
                }
                if (mc.nameAsString == "calculateComparatorOutput" && mc.arguments.size == 2) {
                    val staticOwner = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                    if (staticOwner == "net.fabricmc.fabric.api.transfer.v1.storage.StorageUtil") {
                        val txArg = mc.arguments[1]
                        if (!resolver.isPureExpression(txArg)) {
                            addUniqueRefusal(
                                "fabric.1182.fapi.transfer-v1",
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot drop non-pure TransactionContext '$txArg' in StorageUtil.calculateComparatorOutput."
                            )
                        } else {
                            val before = mc.toString()
                            mc.setArguments(NodeList(mc.arguments[0].clone()))
                            mark("fabric.1182.fapi.transfer-v1", line, "Migrate StorageUtil.calculateComparatorOutput(storage, tx) to (storage)", before, mc.toString())
                        }
                    }
                }
            }
            if (migratedCommandV1) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == FAPI_CMD_V1) {
                        imp.setName(FAPI_CMD_V2)
                    }
                }
            }

            // -----------------------------------------------------------------
            // 8. Core MC API Method Renames, MinecraftClient#getHeldItemRenderer, LivingEntity#getXpToDrop, AbstractBlock#onStacksDropped, ScreenHandler#transferSlot
            // -----------------------------------------------------------------
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val line = mc.begin.map { it.line }.orElse(1)
                val sc = mc.scope.orElse(null)

                // MinecraftClient#getHeldItemRenderer() -> getEntityRenderDispatcher().getHeldItemRenderer()
                if (mc.nameAsString == "getHeldItemRenderer" && mc.arguments.isEmpty() && sc != null) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (scType == "net.minecraft.client.MinecraftClient") {
                        val before = mc.toString()
                        mc.setScope(MethodCallExpr(sc.clone(), "getEntityRenderDispatcher"))
                        mark("fabric.1182.api.method-rename", line, "Migrate MinecraftClient#getHeldItemRenderer() via getEntityRenderDispatcher()", before, mc.toString())
                        continue
                    }
                }

                // Constructing a function without side effects proves nothing about decoding
                // aliases, unknown keys or effects when the decoder is later invoked.
                if (mc.nameAsString == "createCodec" && mc.arguments.size == 2 &&
                    sc?.let { resolver.resolveStaticTypeExpr(it) } == "net.minecraft.util.StringIdentifiable"
                ) {
                    val owner = "net.minecraft.util.StringIdentifiable"
                    if (resolver.isEnumNameLookup(mc) &&
                        sdk.sourceIndex?.findMethodsByArity(owner, "createCodec", 2)?.singleOrNull()?.let {
                            it.isStatic && it.paramTypes == listOf("Ljava/util/function/Supplier;", "Ljava/util/function/Function;")
                        } == true && targetIdx?.findMethodsByArity(owner, "createCodec", 1)?.singleOrNull()?.let {
                            it.isStatic && it.paramTypes == listOf("Ljava/util/function/Supplier;")
                        } == true
                    ) {
                        val before = mc.toString()
                        mc.arguments.removeAt(1)
                        mark("fabric.1182.codec.string-identifiable", line,
                            "Use the verified enum name index in StringIdentifiable.createCodec", before, mc.toString())
                        continue
                    }
                    val lookup = mc.arguments[1]
                    val reason = if (lookup is MethodCallExpr) {
                        "[EVALUATION_ORDER_UNSAFE] Cannot drop evaluation of lookup '$lookup' in StringIdentifiable.createCodec."
                    } else {
                        "[NON_LOSSLESS_FEATURE] Cannot prove StringIdentifiable.createCodec decoder '$lookup' equivalent to name lookup for every key."
                    }
                    addUniqueRefusal("fabric.1182.codec.string-identifiable", line, reason)
                    continue
                }

                // LivingEntity#getXpToDrop(player) -> getXpToDrop()
                if (mc.nameAsString == "getXpToDrop" && mc.arguments.size == 1) {
                    val scType = sc?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                        ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                            resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                        }
                    if (resolver.isSubtypeOf(scType, "net.minecraft.entity.LivingEntity", sdkIdx)) {
                        val arg0 = mc.arguments[0]
                        if (!resolver.isPureExpression(arg0)) {
                            addUniqueRefusal(
                                "fabric.1182.api.method-rename",
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot drop non-pure PlayerEntity argument '$arg0' in LivingEntity#getXpToDrop(PlayerEntity)."
                            )
                        } else {
                            val before = mc.toString()
                            mc.setArguments(NodeList())
                            mark("fabric.1182.api.method-rename", line, "Migrate LivingEntity#getXpToDrop(PlayerEntity) to getXpToDrop()", before, mc.toString())
                        }
                        continue
                    }
                }

                // GameOptions 0-arg getter returning SimpleOption<T> in 1.19.2 -> append .getValue()
                if (mc.arguments.isEmpty() && sc != null) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.client.option.GameOptions", sdkIdx)) {
                        val parentCall = mc.parentNode.orElse(null) as? MethodCallExpr
                        val alreadyUnwrapped = parentCall != null &&
                            parentCall.scope.orElse(null) === mc &&
                            (parentCall.nameAsString == "getValue" || parentCall.nameAsString == "setValue")
                        if (!alreadyUnwrapped) {
                            val becameSimpleOption = if (sdkIdx != null && targetIdx != null) {
                                val srcRet = sdkIdx.findMethodsByArity("net.minecraft.client.option.GameOptions", mc.nameAsString, 0)
                                    .map { it.returnType }.distinct().singleOrNull()
                                val dstRet = targetIdx.findMethodsByArity("net.minecraft.client.option.GameOptions", mc.nameAsString, 0)
                                    .map { it.returnType }.distinct().singleOrNull()
                                srcRet != null &&
                                    srcRet != "Lnet/minecraft/client/option/SimpleOption;" &&
                                    dstRet == "Lnet/minecraft/client/option/SimpleOption;"
                            } else {
                                mc.nameAsString in setOf("getViewDistance", "getCloudRenderMode")
                            }
                            if (becameSimpleOption) {
                                val before = mc.toString()
                                val wrapped = MethodCallExpr(mc.clone(), "getValue")
                                mc.replace(wrapped)
                                mark(
                                    "fabric.1182.options.simple-option-getter",
                                    line,
                                    "Unwrap 1.19.2 GameOptions#${mc.nameAsString}() SimpleOption via .getValue()",
                                    before,
                                    wrapped.toString(),
                                )
                                continue
                            }
                        }
                    }
                }

                // Text#asString() -> Text#getString()
                if (mc.nameAsString == "asString" && mc.arguments.isEmpty() && sc != null) {
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (resolver.isSubtypeOf(scType, "net.minecraft.text.Text", sdkIdx)) {
                        val before = mc.toString()
                        mc.setName("getString")
                        mark(
                            "fabric.1182.text.as-string",
                            line,
                            "Migrate removed Text#asString() to Text#getString()",
                            before,
                            mc.toString(),
                        )
                        continue
                    }
                }

                // MinecraftServer#getSinglePlayerName() -> (server.getHostProfile() != null ? server.getHostProfile().getName() : null)
                if (mc.nameAsString == "getSinglePlayerName" && mc.arguments.isEmpty()) {
                    val scType = sc?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                        ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                            resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                        }
                    if (resolver.isSubtypeOf(scType, "net.minecraft.server.MinecraftServer", sdkIdx)) {
                        if (sc != null && !resolver.isPureExpression(sc)) {
                            addUniqueRefusal(
                                "fabric.1182.server.singleplayer-host",
                                line,
                                "[EVALUATION_ORDER_UNSAFE] Cannot duplicate non-pure MinecraftServer receiver '$sc' when migrating getSinglePlayerName() to getHostProfile()."
                            )
                        } else {
                            val before = mc.toString()
                            val profileCall1 = if (sc != null) MethodCallExpr(sc.clone(), "getHostProfile") else MethodCallExpr("getHostProfile")
                            val profileCall2 = if (sc != null) MethodCallExpr(sc.clone(), "getHostProfile") else MethodCallExpr("getHostProfile")
                            val replacement = EnclosedExpr(
                                ConditionalExpr(
                                    BinaryExpr(profileCall1, NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS),
                                    MethodCallExpr(profileCall2, "getName"),
                                    NullLiteralExpr(),
                                )
                            )
                            mc.replace(replacement)
                            mark(
                                "fabric.1182.server.singleplayer-host",
                                line,
                                "Migrate MinecraftServer#getSinglePlayerName() to null-safe getHostProfile().getName()",
                                before,
                                replacement.toString(),
                            )
                        }
                        continue
                    }
                }
                if (mc.nameAsString == "setSinglePlayerName" && mc.arguments.size == 1) {
                    val scType = sc?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                        ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                            resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                        }
                    if (resolver.isSubtypeOf(scType, "net.minecraft.server.MinecraftServer", sdkIdx)) {
                        addUniqueRefusal(
                            "fabric.1182.server.singleplayer-host",
                            line,
                            "[NON_LOSSLESS_FEATURE] MinecraftServer#setSinglePlayerName(String) was replaced by setHostProfile(GameProfile) in 1.19.2."
                        )
                        continue
                    }
                }

                // Exact 1-to-1 method renames
                for (spec in METHOD_RENAMES) {
                    if (mc.nameAsString != spec.oldName || mc.arguments.size != spec.arity) continue
                    val matched = if (spec.isStatic) {
                        sc != null && resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') == spec.ownerFqn
                    } else {
                        val scType = sc?.let { resolver.resolveExprType(it, sdkIdx)?.replace('$', '.') }
                            ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                                resolver.collectHierarchyFqns(cls, sdkIdx).firstOrNull { it.startsWith("net.minecraft.") }
                            }
                        resolver.isSubtypeOf(scType, spec.ownerFqn, sdkIdx)
                    }
                    if (matched) {
                        val before = mc.toString()
                        mc.setName(spec.newName)
                        mark("fabric.1182.api.method-rename", line, "Rename ${spec.ownerFqn.substringAfterLast('.')}#${spec.oldName} to ${spec.newName}", before, mc.toString())
                        break
                    }
                }
            }

            // -----------------------------------------------------------------
            // 9b. net.minecraft.resource.Resource no longer implements Closeable in 1.19.2
            // -----------------------------------------------------------------
            val resourceNonCloseable = targetIdx == null ||
                (!targetIdx.isSubtype("net.minecraft.resource.Resource", "java.lang.AutoCloseable") &&
                    !targetIdx.hasMethod("net.minecraft.resource.Resource", "close", "()V"))
            if (resourceNonCloseable) {
                for (tryStmt in cu.findAll(TryStmt::class.java).toList().reversed()) {
                    if (tryStmt.resources.isEmpty()) continue
                    val isResourceFlags = tryStmt.resources.map { res ->
                        when (res) {
                            is VariableDeclarationExpr -> resolver.resolveTypeFqn(res.elementType)?.replace('$', '.') == "net.minecraft.resource.Resource"
                            is NameExpr -> resolver.resolveExprType(res, sdkIdx)?.replace('$', '.') == "net.minecraft.resource.Resource"
                            else -> false
                        }
                    }
                    if (isResourceFlags.none { it }) continue
                    val line = tryStmt.begin.map { it.line }.orElse(1)
                    val prefixCount = isResourceFlags.takeWhile { it }.size
                    if (isResourceFlags.drop(prefixCount).any { it }) {
                        addUniqueRefusal(
                            "fabric.1182.resource.non-closeable",
                            line,
                            "[EVALUATION_ORDER_UNSAFE] Resource entry in try-with-resources follows another closeable resource; hoisting would alter initialization/close order."
                        )
                        continue
                    }
                    val leadingResources = tryStmt.resources.take(prefixCount)
                    val remResources = tryStmt.resources.drop(prefixCount)
                    val bindings = linkedMapOf<String, Node?>()
                    val hoistedStmts = mutableListOf<Statement>()
                    for (res in leadingResources) {
                        when (res) {
                            is VariableDeclarationExpr -> {
                                res.variables.forEach { bindings[it.nameAsString] = it }
                                hoistedStmts.add(ExpressionStmt(res.clone()))
                            }
                            is NameExpr -> bindings[res.nameAsString] = resolver.resourceBinding(res)
                        }
                    }
                    if (bindings.containsValue(null)) {
                        addUniqueRefusal("fabric.1182.resource.non-closeable", line,
                            "[AMBIGUOUS_TARGET] Cannot resolve the try resource declaration.")
                        continue
                    }
                    val hasUnclosedStreamInBody = tryStmt.tryBlock.findAll(MethodCallExpr::class.java).any { mc ->
                        if (mc.nameAsString != "getInputStream" && mc.nameAsString != "getReader") return@any false
                        val sc = mc.scope.orElse(null) as? NameExpr ?: return@any false
                        val resource = bindings[sc.nameAsString] ?: return@any false
                        val binding = resolver.resourceBinding(sc)
                        if (binding != null && binding !== resource) return@any false
                        val inNestedTryResource = mc.findAncestor(TryStmt::class.java)
                            .map { t -> t !== tryStmt && t.resources.any { r -> r === mc || mc.isDescendantOf(r) } }
                            .orElse(false)
                        !inNestedTryResource
                    }
                    if (hasUnclosedStreamInBody) {
                        addUniqueRefusal(
                            "fabric.1182.resource.non-closeable",
                            line,
                            "[NON_LOSSLESS_FEATURE] Resource#getInputStream()/getReader() inside try body relied on 1.18.2 Resource#close(); wrap the opened stream in try-with-resources explicitly in 1.19.2."
                        )
                        continue
                    }
                    val before = tryStmt.toString()
                    // Resolve on the attached AST. A clone has neither the try declaration
                    // nor the scopes of an existing-variable resource (try (r)).
                    val closes = tryStmt.tryBlock.findAll(ExpressionStmt::class.java).filter { stmt ->
                        val call = stmt.expression as? MethodCallExpr ?: return@filter false
                        val receiver = call.scope.orElse(null) as? NameExpr ?: return@filter false
                        val resource = bindings[receiver.nameAsString] ?: return@filter false
                        if (call.nameAsString != "close" || call.arguments.isNotEmpty()) return@filter false
                        val binding = resolver.resourceBinding(receiver)
                        if (binding == null) {
                            addUniqueRefusal("fabric.1182.resource.non-closeable", line,
                                "[AMBIGUOUS_TARGET] Cannot bind nested close receiver '$receiver' to the try resource.")
                        }
                        binding === resource
                    }
                    for (stmt in closes) {
                        if (!stmt.remove()) stmt.replace(EmptyStmt())
                    }
                    val bodyClone = tryStmt.tryBlock.clone()
                    val outerStmts = NodeList<Statement>()
                    hoistedStmts.forEach { outerStmts.add(it) }
                    if (remResources.isNotEmpty()) {
                        val innerTry = TryStmt()
                        innerTry.setResources(NodeList(remResources.map { it.clone() }))
                        innerTry.setTryBlock(bodyClone)
                        outerStmts.add(innerTry)
                    } else {
                        bodyClone.statements.forEach { outerStmts.add(it.clone()) }
                    }
                    val hasCatchOrFinally = tryStmt.catchClauses.isNotEmpty() || tryStmt.finallyBlock.isPresent
                    if (hasCatchOrFinally) {
                        tryStmt.setResources(NodeList())
                        tryStmt.setTryBlock(BlockStmt(outerStmts))
                        mark(
                            "fabric.1182.resource.non-closeable",
                            line,
                            "Hoist non-Closeable 1.19.2 Resource out of try-with-resources while preserving catch/finally",
                            before,
                            tryStmt.toString(),
                        )
                    } else {
                        val replacement = BlockStmt(outerStmts)
                        tryStmt.replace(replacement)
                        mark(
                            "fabric.1182.resource.non-closeable",
                            line,
                            "Hoist non-Closeable 1.19.2 Resource out of try-with-resources",
                            before,
                            replacement.toString(),
                        )
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "close" || mc.arguments.isNotEmpty()) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    val scType = resolver.resolveExprType(sc, sdkIdx)?.replace('$', '.')
                    if (scType == "net.minecraft.resource.Resource") {
                        addUniqueRefusal(
                            "fabric.1182.resource.non-closeable",
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] net.minecraft.resource.Resource#close() was removed in 1.19.2; close the opened InputStream/BufferedReader directly."
                        )
                    }
                }
            }

            // Override migration: AbstractBlock#onStacksDropped(state, world, pos, stack) -> (..., boolean dropExperience)
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val parents = resolver.collectHierarchyFqns(cls, sdkIdx)
                if ("net.minecraft.block.AbstractBlock" in parents || "net.minecraft.block.Block" in parents) {
                    for (md in cls.methods) {
                        if (md.nameAsString == "onStacksDropped" && md.parameters.size == 4) {
                            val before = md.declarationAsString
                            val dropExpName = if (md.body.map { b -> b.findAll(VariableDeclarator::class.java).any { it.nameAsString == "dropExperience" } }.orElse(false)) {
                                "_mpDropExperience"
                            } else {
                                "dropExperience"
                            }
                            md.addParameter("boolean", dropExpName)
                            md.body.ifPresent { body ->
                                for (call in body.findAll(MethodCallExpr::class.java)) {
                                    if (call.nameAsString == "onStacksDropped" && call.arguments.size == 4 && call.scope.map { it is SuperExpr }.orElse(false)) {
                                        call.addArgument(NameExpr(dropExpName))
                                    }
                                }
                            }
                            mark(
                                "fabric.1182.block.on-stacks-dropped",
                                md.begin.map { it.line }.orElse(1),
                                "Add trailing boolean dropExperience parameter to AbstractBlock#onStacksDropped override",
                                before,
                                md.declarationAsString,
                            )
                        }
                    }
                }

                // Concrete ScreenHandler subclasses must implement abstract transferSlot(PlayerEntity, int) in 1.19.2
                if (!cls.isInterface && !cls.isAbstract && "net.minecraft.screen.ScreenHandler" in parents) {
                    val hasTransferSlot = cls.methods.any { it.nameAsString == "transferSlot" && it.parameters.size == 2 }
                    // Only inject when direct/immediate superclass in MC is ScreenHandler (avoid duplicating if a project parent already defines it)
                    val parentDefinesTransfer = parents.any { pFqn ->
                        val pDecl = allTypes[pFqn] as? ClassOrInterfaceDeclaration
                        pDecl != null && pDecl.methods.any { it.nameAsString == "transferSlot" && it.parameters.size == 2 }
                    }
                    if (!hasTransferSlot && !parentDefinesTransfer) {
                        val methodDecl = StaticJavaParser.parseBodyDeclaration(
                            """
                            @Override
                            public net.minecraft.item.ItemStack transferSlot(net.minecraft.entity.player.PlayerEntity player, int index) {
                                return net.minecraft.item.ItemStack.EMPTY;
                            }
                            """.trimIndent()
                        )
                        cls.addMember(methodDecl)
                        mark(
                            "fabric.1182.screen.transfer-slot",
                            cls.begin.map { it.line }.orElse(1),
                            "Implement newly abstract ScreenHandler#transferSlot(PlayerEntity, int) preserving 1.18.2 ItemStack.EMPTY default",
                            cls.nameAsString,
                            "transferSlot(PlayerEntity, int)",
                        )
                    }
                }
            }

            // -----------------------------------------------------------------
            // 9. Random -> net.minecraft.util.math.random.Random (SDK-backed)
            // -----------------------------------------------------------------
            Fabric1182RandomRewriter.rewrite(file, cu, resolver, sdk, ::mark, refusals)

            // -----------------------------------------------------------------
            // 10. Declarative 1-to-1 class renames (from class-renames.tsv)
            // -----------------------------------------------------------------
            if (activeClassRenames.isNotEmpty()) {
                val importedOldClasses = cu.imports
                    .filter { !it.isStatic && !it.isAsterisk && it.nameAsString in activeClassRenames }
                    .map { it.nameAsString }
                    .toSet()
                val importedTargetFqns = linkedSetOf<String>()
                for (oldFqn in importedOldClasses) {
                    val newFqn = activeClassRenames[oldFqn] ?: continue
                    val newSimple = newFqn.substringAfterLast('.')
                    val collides = cu.imports.any {
                        !it.isStatic && !it.isAsterisk && it.nameAsString != oldFqn && it.nameAsString.substringAfterLast('.') == newSimple
                    } || cu.types.any { it.nameAsString == newSimple }
                    if (!collides) importedTargetFqns.add(newFqn)
                }

                // Rewrite static qualified/unqualified accesses on moved classes (e.g. net.minecraft.client.gui.screen.ScreenTexts.DONE)
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    val newFqn = activeClassRenames[scopeFqn] ?: continue
                    if (fa.scope is FieldAccessExpr || scopeFqn.substringAfterLast('.') != newFqn.substringAfterLast('.')) {
                        val before = fa.toString()
                        val newScope = typeScopeExpr(fa, newFqn, fa.scope is FieldAccessExpr)
                        fa.setScope(newScope)
                        mark("fabric.1182.api.class-rename", fa.begin.map { it.line }.orElse(1), "Retarget static class reference $scopeFqn -> $newFqn", before, fa.toString())
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scopeFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: continue
                    val newFqn = activeClassRenames[scopeFqn] ?: continue
                    if (sc is FieldAccessExpr || scopeFqn.substringAfterLast('.') != newFqn.substringAfterLast('.')) {
                        val before = mc.toString()
                        val newScope = typeScopeExpr(mc, newFqn, sc is FieldAccessExpr)
                        mc.setScope(newScope)
                        mark("fabric.1182.api.class-rename", mc.begin.map { it.line }.orElse(1), "Retarget static class call $scopeFqn -> $newFqn", before, mc.toString())
                    }
                }

                resolver.rewriteTypeReferences(activeClassRenames, importedTargetFqns) { fromFqn, toFqn, line ->
                    mark("fabric.1182.api.class-rename", line, "Migrate class type $fromFqn -> $toFqn", fromFqn, toFqn)
                }

                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val oldFqn = imp.nameAsString
                    val newFqn = activeClassRenames[oldFqn] ?: continue
                    val line = imp.begin.map { it.line }.orElse(1)
                    if (newFqn in importedTargetFqns && cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == newFqn }) {
                        imp.setName(newFqn)
                        mark("fabric.1182.api.class-rename", line, "Update import $oldFqn -> $newFqn", oldFqn, newFqn)
                    } else {
                        imp.remove()
                        mark("fabric.1182.api.class-rename", line, "Remove migrated import $oldFqn", oldFqn, "(removed)")
                    }
                }
            }

            // -----------------------------------------------------------------
            // 11. Text subclass type migration & obsolete import cleanup
            // -----------------------------------------------------------------
            val fileHasTextTypeRefusal = refusals.any { it.file == file && it.ruleId == "fabric.1182.text-component-type" }
            if (!fileHasTextTypeRefusal) {
                var needsMutableTextImport = false
                val hadRemovedImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in TEXT_SUBCLASSES_TO_MUTABLE }
                val importedTargets = if (hadRemovedImport || cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.text.MutableText" }) {
                    setOf("net.minecraft.text.MutableText")
                } else {
                    emptySet()
                }
                val rewrittenTypes = resolver.rewriteTypeReferences(TEXT_SUBCLASSES_TO_MUTABLE, importedTargets) { fromFqn, toFqn, line ->
                    if (toFqn == "net.minecraft.text.MutableText") needsMutableTextImport = true
                    mark(
                        "fabric.1182.text-component-type",
                        line,
                        "Migrate $fromFqn type reference to $toFqn",
                        fromFqn,
                        toFqn,
                    )
                }
                if (needsMutableTextImport && hadRemovedImport) {
                    ensureImport(cu, "net.minecraft.text.MutableText")
                }
                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val oldFqn = imp.nameAsString
                    val isMigratedNbt = (oldFqn == "net.minecraft.text.NbtText" || oldFqn in NBT_TEXT_DATA_SOURCES) &&
                        refusals.none { it.file == file && it.ruleId == "fabric.1182.text-component-factory" }
                    if (oldFqn !in TEXT_SUBCLASSES_TO_MUTABLE && !isMigratedNbt) continue
                    val line = imp.begin.map { it.line }.orElse(1)
                    imp.remove()
                    mark(
                        "fabric.1182.text-component-type",
                        line,
                        "Remove obsolete 1.18.2 import $oldFqn",
                        oldFqn,
                        "(removed)",
                    )
                }
                if (rewrittenTypes > 0 && needsMutableTextImport && cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.text.MutableText" }) {
                    if (cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "MutableText" && it.scope.isEmpty }) {
                        ensureImport(cu, "net.minecraft.text.MutableText")
                    }
                }
            }

            if (modified) {
                modifiedFiles.add(file)
            }
        }

        // ---------------------------------------------------------------------
        // 12. Cross-file CommandRegistryAccess threading for 1.19.2 command argument factories
        //     (BlockStateArgumentType.blockState, BlockPredicateArgumentType.blockPredicate,
        //      ItemStackArgumentType.itemStack, ItemPredicateArgumentType.itemPredicate)
        // ---------------------------------------------------------------------
        fun findInScopeCommandRegistryAccess(anchor: Node, r: Fabric1182AstResolver): String? {
            var cur: Node? = anchor
            while (cur != null) {
                when (cur) {
                    is CallableDeclaration<*> -> {
                        val p = cur.parameters.firstOrNull {
                            r.resolveTypeFqn(it.type)?.replace('$', '.') == "net.minecraft.command.CommandRegistryAccess"
                        }
                        if (p != null) return p.nameAsString
                    }
                    is LambdaExpr -> {
                        if (cur.parameters.size == 3) {
                            var argNode: Node = cur
                            while (argNode.parentNode.orElse(null) is EnclosedExpr) {
                                argNode = argNode.parentNode.get()
                            }
                            val parentCall = argNode.parentNode.orElse(null) as? MethodCallExpr
                            if (parentCall != null && parentCall.nameAsString == "register" && parentCall.arguments.size == 1) {
                                val fa = parentCall.scope.orElse(null) as? FieldAccessExpr
                                if (fa != null && fa.nameAsString == "EVENT") {
                                    val owner = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                                    if (owner == FAPI_CMD_V2 || owner == FAPI_CMD_V1) {
                                        return cur.parameters[1].nameAsString
                                    }
                                }
                            }
                        }
                    }
                }
                cur = cur.parentNode.orElse(null)
            }
            return null
        }

        data class HelperCallSite(
            val callerFile: Path,
            val call: MethodCallExpr,
            val accessVarName: String?,
        )

        val upgradedHelpers = linkedMapOf<MethodDeclaration, String>()
        for ((file, cu) in parsed) {
            val r = resolversByFile[file] ?: continue
            val factoryCalls = cu.findAll(MethodCallExpr::class.java).filter { mc ->
                if (mc.arguments.isNotEmpty()) return@filter false
                val sc = mc.scope.orElse(null) ?: return@filter false
                val owner = r.resolveStaticTypeExpr(sc)?.replace('$', '.') ?: return@filter false
                val expectedMethod = COMMAND_REGISTRY_ACCESS_FACTORIES[owner] ?: return@filter false
                mc.nameAsString == expectedMethod &&
                    (targetIdx == null || targetIdx.findMethodsByArity(owner, expectedMethod, 1).any {
                        it.paramTypes.firstOrNull() == "Lnet/minecraft/command/CommandRegistryAccess;"
                    })
            }
            if (factoryCalls.isEmpty()) continue

            for (mc in factoryCalls) {
                val line = mc.begin.map { it.line }.orElse(1)
                val directAccess = findInScopeCommandRegistryAccess(mc, r)
                if (directAccess != null) {
                    val before = mc.toString()
                    mc.addArgument(NameExpr(directAccess))
                    modifiedFiles.add(file)
                    accepted.add("fabric.1182.command.registry-access-arg")
                    changes.add(
                        Change(
                            file,
                            line,
                            "Pass in-scope CommandRegistryAccess '$directAccess' to ${mc.nameAsString}(...)",
                            before,
                            mc.toString(),
                            Confidence.HIGH,
                            "fabric.1182.command.registry-access-arg",
                        )
                    )
                    continue
                }
                val enclosingMd = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                val enclosingCls = enclosingMd?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                if (enclosingMd != null && enclosingMd.isStatic && enclosingCls != null) {
                    val alreadyParam = upgradedHelpers[enclosingMd]
                    if (alreadyParam != null) {
                        val before = mc.toString()
                        mc.addArgument(NameExpr(alreadyParam))
                        modifiedFiles.add(file)
                        accepted.add("fabric.1182.command.registry-access-arg")
                        changes.add(
                            Change(
                                file,
                                line,
                                "Pass threaded CommandRegistryAccess '$alreadyParam' to ${mc.nameAsString}(...)",
                                before,
                                mc.toString(),
                                Confidence.HIGH,
                                "fabric.1182.command.registry-access-arg",
                            )
                        )
                        continue
                    }
                    val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                    val ownerFqn = if (pkg.isEmpty()) enclosingCls.nameAsString else "$pkg.${enclosingCls.nameAsString}"
                    val targetName = enclosingMd.nameAsString
                    val targetArity = enclosingMd.parameters.size
                    val callSites = mutableListOf<HelperCallSite>()
                    var hasMethodRef = false
                    for ((cFile, cCu) in parsed) {
                        val cr = resolversByFile[cFile] ?: continue
                        for (mref in cCu.findAll(MethodReferenceExpr::class.java)) {
                            if (mref.identifier != targetName) continue
                            val mScope = cr.resolveStaticTypeExpr(mref.scope)?.replace('$', '.')
                            if (mScope == ownerFqn) hasMethodRef = true
                        }
                        for (call in cCu.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString != targetName || call.arguments.size != targetArity) continue
                            val callSc = call.scope.orElse(null)
                            val matchesTarget = if (callSc != null) {
                                cr.resolveStaticTypeExpr(callSc)?.replace('$', '.') == ownerFqn
                            } else {
                                cFile == file && call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === enclosingCls
                            }
                            if (matchesTarget) {
                                callSites.add(HelperCallSite(cFile, call, findInScopeCommandRegistryAccess(call, cr)))
                            }
                        }
                    }
                    if (callSites.isNotEmpty() && !hasMethodRef && callSites.all { it.accessVarName != null }) {
                        val usedNames = enclosingMd.parameters.map { it.nameAsString }.toSet() +
                            enclosingMd.findAll(VariableDeclarator::class.java).map { it.nameAsString }
                        val paramName = if ("registryAccess" !in usedNames) "registryAccess" else "_mpRegistryAccess"
                        val craFqn = "net.minecraft.command.CommandRegistryAccess"
                        val canShorten = r.isSimpleNameSafeAt(enclosingMd, "CommandRegistryAccess", craFqn, willImportTarget = true, allowVarCollision = true)
                        val craType = if (canShorten) {
                            ensureImport(cu, craFqn)
                            ClassOrInterfaceType(null, "CommandRegistryAccess")
                        } else {
                            r.buildQualifiedType(craFqn)
                        }
                        val beforeDecl = enclosingMd.declarationAsString
                        enclosingMd.addParameter(Parameter(craType, paramName))
                        upgradedHelpers[enclosingMd] = paramName
                        modifiedFiles.add(file)
                        accepted.add("fabric.1182.command.registry-access-arg")
                        changes.add(
                            Change(
                                file,
                                enclosingMd.begin.map { it.line }.orElse(1),
                                "Thread CommandRegistryAccess parameter into static command helper ${enclosingCls.nameAsString}#$targetName",
                                beforeDecl,
                                enclosingMd.declarationAsString,
                                Confidence.HIGH,
                                "fabric.1182.command.registry-access-arg",
                            )
                        )
                        for (site in callSites) {
                            val beforeCall = site.call.toString()
                            site.call.addArgument(NameExpr(site.accessVarName!!))
                            modifiedFiles.add(site.callerFile)
                            accepted.add("fabric.1182.command.registry-access-arg")
                            changes.add(
                                Change(
                                    site.callerFile,
                                    site.call.begin.map { it.line }.orElse(1),
                                    "Forward CommandRegistryAccess '${site.accessVarName}' to ${enclosingCls.nameAsString}#$targetName",
                                    beforeCall,
                                    site.call.toString(),
                                    Confidence.HIGH,
                                    "fabric.1182.command.registry-access-arg",
                                )
                            )
                        }
                        val beforeMc = mc.toString()
                        mc.addArgument(NameExpr(paramName))
                        changes.add(
                            Change(
                                file,
                                line,
                                "Pass threaded CommandRegistryAccess '$paramName' to ${mc.nameAsString}(...)",
                                beforeMc,
                                mc.toString(),
                                Confidence.HIGH,
                                "fabric.1182.command.registry-access-arg",
                            )
                        )
                        continue
                    }
                }
                refusals.add(
                    RuleRefusal(
                        "fabric.1182.command.registry-access-arg",
                        file,
                        line,
                        "[NON_LOSSLESS_FEATURE] 1.19.2 requires CommandRegistryAccess argument for '$mc', but no CommandRegistryAccess is in lexical scope or safely threadable from all callers."
                    )
                )
            }
        }

        for (file in modifiedFiles) {
            parsed[file]?.let { edits.replace(file, it.toString()) }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
