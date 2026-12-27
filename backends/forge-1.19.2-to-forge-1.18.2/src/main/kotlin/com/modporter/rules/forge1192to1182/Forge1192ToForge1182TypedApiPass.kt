package com.modporter.rules.forge1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_MISSING_TARGET_SDK
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_NON_LOSSLESS_FEATURE
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_SHADOWED_OWNER
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_UNSUPPORTED_LOADER_API
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isTypeShadowed
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.lineOf
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.refusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Type-aware JavaParser 17 AST migration pass for Forge 1.19.2 -> Forge 1.18.2.
 * Orchestrates generic, lexical-scope-guarded, SDK-verified rewriters for:
 * - Component.literal/translatable/empty/keybind/score/selector -> 1.18.2 *Component classes
 * - RandomSource -> java.util.Random (with explicit refusal for non-lossless methods/factories)
 * - Registries, ForgeCapabilities, RegisterEvent, MissingMappingsEvent, color/particle/accessor events
 * - ModelData, QuadTransformers, BakedModel, ModelEvent, IClientItemExtensions, RegisterKeyMappingsEvent, gameplay APIs
 * - Strictly 1-to-1 reversible class renames from routes/forge1192to1182/class-renames.tsv
 * - Explicit refusals for 1.19-only features (warden/allay/frog/sculk/mangrove, chat signing,
 *   FluidType, ChunkRenderTypeSet, getAppearance, animation keyframes, and SDK-proven missing vanilla constants)
 */
internal class Forge1192ToForge1182TypedApiPass(
    private val sdkContext: Forge1192BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.18.2 typed Java AST migration"
    override val order = 30
    override val registeredRuleIds = ALL_RULE_IDS

    companion object {
        const val RULE_TEXT_COMPONENTS = "forge1192-1182.text-components"
        const val RULE_RANDOM_SOURCE = "forge1192-1182.random-source"
        const val RULE_CLASS_RENAMES = "forge1192-1182.class-renames"
        const val RULE_UNSUPPORTED_119_FEATURE = "forge1192-1182.unsupported-119-feature"

        val ALL_RULE_IDS = setOf(
            RULE_TEXT_COMPONENTS,
            RULE_RANDOM_SOURCE,
            RULE_CLASS_RENAMES,
            RULE_UNSUPPORTED_119_FEATURE,
        ) + Forge1192RegistryAndEventRewriters.ALL_RULE_IDS + Forge1192ClientAndGameplayRewriters.ALL_RULE_IDS

        private const val COMPONENT_FQN = "net.minecraft.network.chat.Component"
        private const val TEXT_COMPONENT_FQN = "net.minecraft.network.chat.TextComponent"
        private const val TRANSLATABLE_COMPONENT_FQN = "net.minecraft.network.chat.TranslatableComponent"
        private const val KEYBIND_COMPONENT_FQN = "net.minecraft.network.chat.KeybindComponent"
        private const val SCORE_COMPONENT_FQN = "net.minecraft.network.chat.ScoreComponent"
        private const val SELECTOR_COMPONENT_FQN = "net.minecraft.network.chat.SelectorComponent"
        private const val RANDOM_SOURCE_FQN = "net.minecraft.util.RandomSource"
        private const val JAVA_RANDOM_FQN = "java.util.Random"

        private val LOSSY_RANDOM_SOURCE_METHODS = setOf(
            "fork",
            "forkPositional",
            "consumeCount",
            "nextIntBetweenInclusive",
            "triangle",
            "createThreadSafe",
            "createNewThreadLocalInstance",
            "createInsecure",
        )

        private val UNSUPPORTED_119_EXACT_IMPORTS = mapOf(
            "net.minecraft.network.chat.PlayerChatMessage" to (CAT_NON_LOSSLESS_FEATURE to "1.19 chat signing (PlayerChatMessage) has no 1.18.2 equivalent"),
            "net.minecraft.network.chat.MessageSignature" to (CAT_NON_LOSSLESS_FEATURE to "1.19 chat signing (MessageSignature) has no 1.18.2 equivalent"),
            "net.minecraft.network.chat.SignedMessageChain" to (CAT_NON_LOSSLESS_FEATURE to "1.19 chat signing (SignedMessageChain) has no 1.18.2 equivalent"),
            "net.minecraft.network.chat.LastSeenMessages" to (CAT_NON_LOSSLESS_FEATURE to "1.19 chat signing (LastSeenMessages) has no 1.18.2 equivalent"),
            "net.minecraft.world.entity.player.ProfilePublicKey" to (CAT_NON_LOSSLESS_FEATURE to "1.19 ProfilePublicKey chat-signing API has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.SculkCatalystBlock" to (CAT_MISSING_TARGET_SDK to "1.19 deep-dark sculk catalyst block has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.SculkShriekerBlock" to (CAT_MISSING_TARGET_SDK to "1.19 deep-dark sculk shrieker block has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.SculkBlock" to (CAT_MISSING_TARGET_SDK to "1.19 deep-dark sculk block has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.SculkBehaviour" to (CAT_MISSING_TARGET_SDK to "1.19 deep-dark SculkBehaviour has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.SculkSpreader" to (CAT_MISSING_TARGET_SDK to "1.19 deep-dark SculkSpreader has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.MangrovePropaguleBlock" to (CAT_MISSING_TARGET_SDK to "1.19 mangrove propagule block has no 1.18.2 equivalent"),
            "net.minecraft.world.level.block.MudBlock" to (CAT_MISSING_TARGET_SDK to "1.19 mud block has no 1.18.2 equivalent"),
            "net.minecraft.world.item.InstrumentItem" to (CAT_MISSING_TARGET_SDK to "1.19 goat horn InstrumentItem has no 1.18.2 equivalent"),
            "net.minecraft.world.entity.vehicle.ChestBoat" to (CAT_MISSING_TARGET_SDK to "1.19 ChestBoat entity has no 1.18.2 equivalent"),
            "net.minecraft.world.entity.AnimationState" to (CAT_MISSING_TARGET_SDK to "1.19 entity AnimationState has no 1.18.2 equivalent"),
            "net.minecraftforge.common.world.BiomeModifier" to (CAT_UNSUPPORTED_LOADER_API to "1.19 Forge BiomeModifier has no lossless 1.18.2 auto-lowering"),
            "net.minecraftforge.fluids.FluidType" to (CAT_NON_LOSSLESS_FEATURE to "1.19 Forge FluidType API has no lossless 1.18.2 FluidAttributes auto-lowering"),
            "net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent" to (CAT_MISSING_TARGET_SDK to "1.19 ChunkTicketLevelUpdatedEvent does not exist in Forge 1.18.2"),
            "net.minecraft.commands.synchronization.ArgumentTypeInfo" to (CAT_MISSING_TARGET_SDK to "1.19 registry-backed ArgumentTypeInfo does not exist in Minecraft 1.18.2"),
            "net.minecraft.commands.synchronization.ArgumentTypeInfos" to (CAT_MISSING_TARGET_SDK to "1.19 registry-backed ArgumentTypeInfos does not exist in Minecraft 1.18.2"),
            "net.minecraft.commands.synchronization.SingletonArgumentInfo" to (CAT_MISSING_TARGET_SDK to "1.19 SingletonArgumentInfo does not exist in Minecraft 1.18.2"),
            "net.minecraft.commands.CommandBuildContext" to (CAT_MISSING_TARGET_SDK to "1.19 CommandBuildContext does not exist in Minecraft 1.18.2"),
        )

        private val UNSUPPORTED_119_PREFIXES = listOf(
            "net.minecraft.world.entity.monster.warden." to "1.19 Warden entity",
            "net.minecraft.world.entity.animal.allay." to "1.19 Allay entity",
            "net.minecraft.world.entity.animal.frog." to "1.19 Frog/Tadpole entity",
            "net.minecraft.client.animation." to "1.19 keyframe animation API",
        )

        internal data class FileOutcome(
            val updatedSource: String?,
            val changes: List<Change>,
            val refusals: List<RuleRefusal>,
        )

        internal fun rewriteUnit(
            file: Path,
            cu: CompilationUnit,
            sdkContext: Forge1192BackportSdkContext,
            projectAddListeners: Set<Pair<String, String>> = cu.findAll(MethodCallExpr::class.java)
                .mapNotNull(Forge1192Listeners::registration).toSet(),
            projectTooltipHandlers: Set<String> = emptySet(),
            projectDelegatedTooltipMethods: Set<String> = emptySet(),
        ): FileOutcome {
            val changes = mutableListOf<Change>()
            val refusals = mutableListOf<RuleRefusal>()
            val neededImports = linkedSetOf<String>()
            val removableImports = linkedSetOf<String>()
            val mappings = sdkContext.mappings

            val explicitImports = cu.imports
                .filter { !it.isStatic && !it.isAsterisk }
                .associate { it.name.identifier to it.nameAsString }
            val wildcardPackages = cu.imports
                .filter { !it.isStatic && it.isAsterisk }
                .map { it.nameAsString }
                .toSet()

            fun hasTopLevelCollision(simpleName: String): Boolean =
                cu.types.any { it.nameAsString == simpleName } ||
                    cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == simpleName && !it.nameAsString.startsWith("net.minecraft.network.chat.") && it.nameAsString != JAVA_RANDOM_FQN }

            // 1. Explicit refusals for 1.19-only unsupported imports
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                if (fqn == "net.minecraftforge.fluids.FluidType" && !imp.isStatic) {
                    val onlyBucketVolume = cu.findAll(ClassOrInterfaceType::class.java).none {
                        it.nameAsString == "FluidType"
                    } && cu.findAll(NameExpr::class.java).filter { it.nameAsString == "FluidType" }.let { refs ->
                        refs.isNotEmpty() && refs.all { ne ->
                            val fa = ne.parentNode.orElse(null) as? FieldAccessExpr
                            fa != null && fa.scope === ne && fa.nameAsString == "BUCKET_VOLUME"
                        }
                    }
                    if (onlyBucketVolume) continue
                }
                val exactHit = UNSUPPORTED_119_EXACT_IMPORTS[fqn]
                if (exactHit != null) {
                    refusals += refusal(RULE_UNSUPPORTED_119_FEATURE, file, imp, exactHit.first, "$fqn: ${exactHit.second}")
                    continue
                }
                if (fqn.startsWith("net.minecraft.network.chat.contents.") &&
                    fqn != "net.minecraft.network.chat.contents.TranslatableFormatException"
                ) {
                    refusals += refusal(RULE_UNSUPPORTED_119_FEATURE, file, imp, CAT_NON_LOSSLESS_FEATURE, "$fqn: 1.19 chat component contents API has no 1.18.2 equivalent")
                    continue
                }
                val prefixHit = UNSUPPORTED_119_PREFIXES.firstOrNull { fqn.startsWith(it.first) }
                if (prefixHit != null) {
                    refusals += refusal(RULE_UNSUPPORTED_119_FEATURE, file, imp, CAT_MISSING_TARGET_SDK, "$fqn: ${prefixHit.second} has no 1.18.2 equivalent")
                }
            }

            // 2. SDK-proven missing vanilla constant checks (Items / Blocks / Biomes / EntityType)
            val srcIdx = sdkContext.sourceIndex
            val dstIdx = sdkContext.targetIndex
            if (srcIdx != null && dstIdx != null) {
                val vanillaOwners = mapOf(
                    "net.minecraft.world.item.Items" to "Lnet/minecraft/world/item/Item;",
                    "net.minecraft.world.level.block.Blocks" to "Lnet/minecraft/world/level/block/Block;",
                    "net.minecraft.world.level.biome.Biomes" to "Lnet/minecraft/resources/ResourceKey;",
                    "net.minecraft.world.entity.EntityType" to "Lnet/minecraft/world/entity/EntityType;",
                )
                val missingBySimple = vanillaOwners.entries.associate { (owner, desc) ->
                    val s = srcIdx.vanillaFieldIds(owner, desc)
                    val d = dstIdx.vanillaFieldIds(owner, desc)
                    val missing = if (s.isNotEmpty() && d.isNotEmpty()) s - d else emptySet()
                    owner.substringAfterLast('.') to (owner to missing)
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val scopeName = fa.scope.toString()
                    val simple = scopeName.substringAfterLast('.')
                    val entry = missingBySimple[simple] ?: continue
                    val (ownerFqn, missingFields) = entry
                    if (missingFields.isEmpty()) continue
                    val owned = scopeName == ownerFqn || explicitImports[simple] == ownerFqn
                    if (!owned) continue
                    val fldLower = fa.nameAsString.lowercase()
                    if (fldLower in missingFields) {
                        refusals += refusal(RULE_UNSUPPORTED_119_FEATURE, file, fa, CAT_MISSING_TARGET_SDK, "$ownerFqn.${fa.nameAsString} is present in 1.19.2 SDK but absent in 1.18.2 SDK")
                    }
                }
            }

            // 3. Registry, ForgeCapabilities, RegisterEvent, MissingMappingsEvent, color/particle/accessor event rewriters
            Forge1192RegistryAndEventRewriters.rewrite(
                file, cu, sdkContext, explicitImports, wildcardPackages,
                neededImports, removableImports, changes, refusals,
            )

            // 4. Client rendering (ModelData, QuadTransformers, BakedModel, ModelEvent, ItemExtensions, KeyMappings) & gameplay APIs
            Forge1192ClientAndGameplayRewriters.rewrite(
                file, cu, sdkContext, explicitImports, wildcardPackages,
                neededImports, removableImports, changes, refusals,
                projectAddListeners, projectTooltipHandlers, projectDelegatedTooltipMethods,
            )

            // 5. Component.* static factory rewrites & CommonComponents.EMPTY -> 1.18.2 *Component classes (post-order for nested calls!)
            fun widenVarToMutableComponent(call: MethodCallExpr) {
                val vd = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator ?: return
                if (vd.initializer.orElse(null) !== call) return
                if (vd.type is com.github.javaparser.ast.type.VarType) {
                    val mcRef = targetTypeRef("net.minecraft.network.chat.MutableComponent", "MutableComponent", ::hasTopLevelCollision, neededImports)
                    vd.setType(StaticJavaParser.parseType(mcRef))
                }
            }
            val commonComponentsFqn = "net.minecraft.network.chat.CommonComponents"
            val hasCommonComponentsImport = explicitImports["CommonComponents"] == commonComponentsFqn ||
                "net.minecraft.network.chat" in wildcardPackages
            var rewroteCommonEmpty = false
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "EMPTY") continue
                val scStr = fa.scope.toString()
                val isCc = scStr == commonComponentsFqn ||
                    (scStr == "CommonComponents" && hasCommonComponentsImport && !isTypeShadowed(fa, "CommonComponents"))
                if (!isCc) continue
                val ref = targetTypeRef(TEXT_COMPONENT_FQN, "TextComponent", ::hasTopLevelCollision, neededImports)
                val repl = FieldAccessExpr(NameExpr(ref), "EMPTY")
                fa.replace(repl)
                rewroteCommonEmpty = true
                changes += Change(file, lineOf(repl), "Rewrite CommonComponents.EMPTY to $ref.EMPTY", "CommonComponents.EMPTY", "$ref.EMPTY", Confidence.HIGH, RULE_TEXT_COMPONENTS)
            }
            if (rewroteCommonEmpty && cu.findAll(NameExpr::class.java).none { it.nameAsString == "CommonComponents" }) {
                removableImports += commonComponentsFqn
            }

            val hasComponentImport = explicitImports["Component"] == COMPONENT_FQN ||
                "net.minecraft.network.chat" in wildcardPackages
            for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                val scopeStr = mref.scope.toString()
                val isComponentRef = scopeStr == COMPONENT_FQN || (scopeStr == "Component" && hasComponentImport)
                if (!isComponentRef) continue
                if (scopeStr == "Component" && isTypeShadowed(mref, "Component")) {
                    refusals += refusal(RULE_TEXT_COMPONENTS, file, mref, CAT_SHADOWED_OWNER, "Shadowed Component qualifier on Component::${mref.identifier}; refusing unsafe rewrite")
                    continue
                }
                when (mref.identifier) {
                    "literal" -> {
                        val ref = targetTypeRef(TEXT_COMPONENT_FQN, "TextComponent", ::hasTopLevelCollision, neededImports)
                        val before = mref.toString()
                        val repl = StaticJavaParser.parseExpression<MethodReferenceExpr>("$ref::new")
                        mref.replace(repl)
                        changes += Change(file, lineOf(repl), "Rewrite Component::literal to $ref::new", before, repl.toString(), Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "translatable", "empty", "keybind", "score", "selector" -> {
                        refusals += refusal(RULE_TEXT_COMPONENTS, file, mref, CAT_NON_LOSSLESS_FEATURE, "Method reference $scopeStr::${mref.identifier} cannot be rewritten losslessly to a constructor reference without extra proof")
                    }
                }
            }

            fun astDepth(n: com.github.javaparser.ast.Node): Int {
                var depth = 0
                var cur = n.parentNode.orElse(null)
                while (cur != null) {
                    depth++
                    cur = cur.parentNode.orElse(null)
                }
                return depth
            }
            val componentCalls = cu.findAll(MethodCallExpr::class.java).sortedByDescending { astDepth(it) }
            for (call in componentCalls) {
                val scopeExpr = call.scope.orElse(null) ?: continue
                val scopeStr = scopeExpr.toString()
                val isFqn = scopeStr == COMPONENT_FQN
                val isSimple = scopeStr == "Component" && hasComponentImport
                if (!isFqn && !isSimple) continue
                if (isSimple && isTypeShadowed(call, "Component")) {
                    refusals += refusal(RULE_TEXT_COMPONENTS, file, call, CAT_SHADOWED_OWNER, "Shadowed Component qualifier on Component.${call.nameAsString}(...); refusing unsafe rewrite")
                    continue
                }
                val line = lineOf(call)
                val args = call.arguments
                when (call.nameAsString) {
                    "literal" -> if (args.size == 1) {
                        widenVarToMutableComponent(call)
                        val ref = targetTypeRef(TEXT_COMPONENT_FQN, "TextComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.literal(...) to new TextComponent(...)", "Component.literal", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "translatable" -> if (args.isNotEmpty()) {
                        widenVarToMutableComponent(call)
                        val ref = targetTypeRef(TRANSLATABLE_COMPONENT_FQN, "TranslatableComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.translatable(...) to new TranslatableComponent(...)", "Component.translatable", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "empty" -> if (args.isEmpty()) {
                        val ref = targetTypeRef(TEXT_COMPONENT_FQN, "TextComponent", ::hasTopLevelCollision, neededImports)
                        val repl = FieldAccessExpr(NameExpr(ref), "EMPTY")
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.empty() to TextComponent.EMPTY", "Component.empty()", "$ref.EMPTY", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "keybind" -> if (args.size == 1) {
                        widenVarToMutableComponent(call)
                        val ref = targetTypeRef(KEYBIND_COMPONENT_FQN, "KeybindComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.keybind(...) to new KeybindComponent(...)", "Component.keybind", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "score" -> if (args.size == 2) {
                        widenVarToMutableComponent(call)
                        val ref = targetTypeRef(SCORE_COMPONENT_FQN, "ScoreComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.score(...) to new ScoreComponent(...)", "Component.score", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                    "selector" -> if (args.size == 2) {
                        widenVarToMutableComponent(call)
                        val ref = targetTypeRef(SELECTOR_COMPONENT_FQN, "SelectorComponent", ::hasTopLevelCollision, neededImports)
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, ref), NodeList(args.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(file, line, "Rewrite Component.selector(...) to new SelectorComponent(...)", "Component.selector", "new $ref", Confidence.HIGH, RULE_TEXT_COMPONENTS)
                    }
                }
            }

            // 6. RandomSource -> java.util.Random (lossless subset; refuse non-lossless methods/factories)
            val hasRandomSourceImport = explicitImports["RandomSource"] == RANDOM_SOURCE_FQN ||
                "net.minecraft.util" in wildcardPackages
            if (hasRandomSourceImport || cu.findAll(ClassOrInterfaceType::class.java).any { it.toString().substringBefore('<') == RANDOM_SOURCE_FQN }) {
                val shadowedTopLevel = cu.types.any { it.nameAsString == "RandomSource" }
                if (shadowedTopLevel) {
                    refusals += refusal(RULE_RANDOM_SOURCE, file, null, CAT_SHADOWED_OWNER, "Top-level declaration RandomSource clashes with import $RANDOM_SOURCE_FQN")
                } else {
                    val hasUserRandom = cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == "Random" && it.nameAsString != JAVA_RANDOM_FQN } ||
                        cu.types.any { it.nameAsString == "Random" }
                    val randomRef = if (hasUserRandom) JAVA_RANDOM_FQN else {
                        neededImports += JAVA_RANDOM_FQN
                        "Random"
                    }
                    for (call in cu.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString in LOSSY_RANDOM_SOURCE_METHODS) {
                            val scopeStr = call.scope.orElse(null)?.toString()
                            val isStaticRs = scopeStr == "RandomSource" || scopeStr == RANDOM_SOURCE_FQN
                            val isResolvedRs = isStaticRs || runCatching {
                                call.scope.orElse(null)?.calculateResolvedType()?.describe() == RANDOM_SOURCE_FQN
                            }.getOrDefault(false)
                            if (isResolvedRs || (call.nameAsString in setOf("fork", "forkPositional", "consumeCount", "nextIntBetweenInclusive") && hasRandomSourceImport)) {
                                refusals += refusal(RULE_RANDOM_SOURCE, file, call, CAT_NON_LOSSLESS_FEATURE, "RandomSource.${call.nameAsString}(...) has no lossless java.util.Random equivalent")
                            }
                        }
                    }
                    for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                        val scopeStr = call.scope.orElse(null)?.toString() ?: continue
                        val isRs = scopeStr == RANDOM_SOURCE_FQN || (scopeStr == "RandomSource" && hasRandomSourceImport)
                        if (!isRs || call.nameAsString != "create") continue
                        if (call.arguments.size > 1) {
                            refusals += refusal(RULE_RANDOM_SOURCE, file, call, CAT_NON_LOSSLESS_FEATURE, "RandomSource.create with ${call.arguments.size} arguments has no lossless java.util.Random equivalent")
                            continue
                        }
                        if (scopeStr == "RandomSource" && isTypeShadowed(call, "RandomSource")) {
                            refusals += refusal(RULE_RANDOM_SOURCE, file, call, CAT_SHADOWED_OWNER, "Shadowed RandomSource qualifier")
                            continue
                        }
                        val repl = ObjectCreationExpr(null, ClassOrInterfaceType(null, randomRef), NodeList(call.arguments.map { it.clone() }))
                        call.replace(repl)
                        changes += Change(
                            file, lineOf(call),
                            "Rewrite RandomSource.create(...) to new Random(...)",
                            "RandomSource.create", "new $randomRef", Confidence.HIGH, RULE_RANDOM_SOURCE,
                        )
                    }
                    for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                        val raw = if (t.scope.isPresent) "${t.scope.get()}.${t.nameAsString}" else t.nameAsString
                        if (raw == RANDOM_SOURCE_FQN) {
                            t.setScope(null)
                            t.setName(randomRef)
                            changes += Change(file, lineOf(t), "Rewrite $RANDOM_SOURCE_FQN to $randomRef", raw, randomRef, Confidence.HIGH, RULE_RANDOM_SOURCE)
                        } else if (raw == "RandomSource" && hasRandomSourceImport) {
                            if (isTypeShadowed(t, "RandomSource")) {
                                refusals += refusal(RULE_RANDOM_SOURCE, file, t, CAT_SHADOWED_OWNER, "Shadowed RandomSource type reference")
                                continue
                            }
                            t.setName(randomRef)
                            changes += Change(file, lineOf(t), "Rewrite RandomSource to $randomRef", raw, randomRef, Confidence.HIGH, RULE_RANDOM_SOURCE)
                        }
                    }
                    if (refusals.none { it.ruleId == RULE_RANDOM_SOURCE }) {
                        removableImports += RANDOM_SOURCE_FQN
                    }
                }
            }

            // 7. Strictly 1-to-1 reversible class renames from class-renames.tsv (including outer-imported nested classes like ModelEvent.BakingCompleted)
            if (mappings.classRenames.isNotEmpty()) {
                val handledNested = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
                val remappedNestedOuters = linkedSetOf<String>()
                for (cit in cu.findAll(ClassOrInterfaceType::class.java).sortedByDescending { it.nameWithScope.length }) {
                    if (cit in handledNested || cit.scope.isEmpty) continue
                    val raw = cit.nameWithScope.substringBefore('<')
                    val first = raw.substringBefore('.')
                    val rest = raw.substringAfter('.')
                    val outerFqn = explicitImports[first] ?: continue
                    val binaryKey = "$outerFqn\$${rest.replace('.', '$')}"
                    val mappedDollar = mappings.classRenames[binaryKey] ?: continue
                    val mappedDots = mappedDollar.replace('$', '.')
                    val before = cit.toString()
                    val renderedType = if ('$' in mappedDollar) {
                        val targetOuter = mappedDollar.substringBefore('$')
                        val targetInner = mappedDollar.substringAfter('$').replace('$', '.')
                        val outerRef = Forge1192BackportNameResolution.targetTypeRef(cu, targetOuter, neededImports)
                        "$outerRef.$targetInner"
                    } else {
                        Forge1192BackportNameResolution.targetTypeRef(cu, mappedDots, neededImports)
                    }
                    val replacement = StaticJavaParser.parseClassOrInterfaceType(renderedType)
                    cit.typeArguments.ifPresent { replacement.setTypeArguments(NodeList(it.map { a -> a.clone() })) }
                    var walk: ClassOrInterfaceType? = cit.scope.orElse(null)
                    while (walk != null) {
                        handledNested += walk
                        walk = walk.scope.orElse(null)
                    }
                    cit.replace(replacement)
                    remappedNestedOuters += outerFqn
                    changes += Change(
                        file, lineOf(replacement),
                        "Rename nested Forge 1.19.2 class $binaryKey to 1.18.2 $mappedDots",
                        before, replacement.toString(), Confidence.HIGH, RULE_CLASS_RENAMES,
                    )
                }
                for (outerFqn in remappedNestedOuters) {
                    val outerSimple = outerFqn.substringAfterLast('.')
                    val stillUsed = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == outerSimple } ||
                        cu.findAll(NameExpr::class.java).any { it.nameAsString == outerSimple }
                    if (!stillUsed && outerFqn !in mappings.classRenames) {
                        removableImports += outerFqn
                    }
                }

                fun lookupClassRename(importFqn: String): String? {
                    mappings.classRenames[importFqn]?.let { return it }
                    var cand = importFqn
                    while (true) {
                        val dot = cand.lastIndexOf('.')
                        if (dot <= 0) return null
                        val tail = cand.substring(dot + 1)
                        if (tail.isEmpty() || !tail[0].isUpperCase()) return null
                        cand = cand.substring(0, dot) + '$' + tail
                        mappings.classRenames[cand]?.let { return it }
                    }
                }

                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val orig = imp.nameAsString
                    val mappedDollar = lookupClassRename(orig) ?: continue
                    val mapped = mappedDollar.replace('$', '.')
                    val oldSimple = orig.substringAfterLast('.')
                    val newSimple = mapped.substringAfterLast('.')
                    if (cu.types.any { it.nameAsString == oldSimple }) {
                        refusals += refusal(RULE_CLASS_RENAMES, file, imp, CAT_SHADOWED_OWNER, "Top-level declaration '$oldSimple' clashes with import $orig")
                        continue
                    }
                    if (oldSimple != newSimple) {
                        if (cu.types.any { it.nameAsString == newSimple }) {
                            refusals += refusal(RULE_CLASS_RENAMES, file, imp, CAT_SHADOWED_OWNER, "Target simple name '$newSimple' clashes with top-level declaration")
                            continue
                        }
                        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                            if (t.scope.isEmpty && t.nameAsString == oldSimple && !isTypeShadowed(t, oldSimple)) {
                                t.setName(newSimple)
                            }
                        }
                        for (ne in cu.findAll(NameExpr::class.java)) {
                            if (ne.nameAsString == oldSimple && !isTypeShadowed(ne, oldSimple)) {
                                ne.setName(newSimple)
                            }
                        }
                    }
                    imp.setName(mapped)
                    changes += Change(
                        file, lineOf(imp),
                        "Rename Forge 1.19.2 class $orig to 1.18.2 $mapped",
                        orig, mapped, Confidence.HIGH, RULE_CLASS_RENAMES,
                    )
                }
            }

            if (refusals.isNotEmpty()) {
                return FileOutcome(null, changes, refusals)
            }
            if (changes.isEmpty()) {
                return FileOutcome(null, emptyList(), emptyList())
            }

            for (fqn in removableImports) {
                cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
            }
            val existingImports = cu.imports.mapTo(linkedSetOf()) { it.nameAsString }
            for (fqn in neededImports) {
                if (fqn !in existingImports) {
                    cu.addImport(ImportDeclaration(fqn, false, false))
                }
            }
            return FileOutcome(cu.toString(), changes, emptyList())
        }

        private fun targetTypeRef(
            fqn: String,
            simple: String,
            hasCollision: (String) -> Boolean,
            neededImports: MutableSet<String>,
        ): String {
            return if (hasCollision(simple)) {
                fqn
            } else {
                neededImports += fqn
                simple
            }
        }
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                passName = name,
                changes = emptyList(),
                errors = listOf("Typed AST migration requires --sdk-lock with valid 1.19.2 and 1.18.2 SDKs"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        com.modporter.core.pipeline.OwnedPaths.validateInputs(project)
        val javaFiles = Forge1192BackportJavaLayout.javaFiles(project, includeTests = false)
        if (javaFiles.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val session = sdkContext.createSourceSolverSession(project) ?: return PassResult(
            passName = name,
            changes = emptyList(),
            errors = listOf("Typed AST migration requires --sdk-lock with valid 1.19.2 and 1.18.2 SDKs"),
            registeredRuleIds = registeredRuleIds,
        )
        return session.use { activeSession ->
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                    .setSymbolResolver(JavaSymbolSolver(activeSession.solver)),
            )
            val allChanges = mutableListOf<Change>()
            val allErrors = mutableListOf<String>()
            val allRefusals = mutableListOf<RuleRefusal>()
            val accepted = mutableListOf<String>()
            val parsedUnits = mutableListOf<Pair<Path, CompilationUnit>>()
            val projectAddListeners = linkedSetOf<Pair<String, String>>()
            val projectTooltipHandlers = linkedSetOf<String>()
            val projectDelegatedTooltipMethods = linkedSetOf<String>()
            for (file in javaFiles) {
                val parsed = parser.parse(Forge1192BackportJavaLayout.readUtf8(file))
                if (!parsed.isSuccessful || parsed.problems.isNotEmpty() || parsed.result.isEmpty) {
                    allErrors += "Failed to parse Java file: ${project.relativize(file)}"
                    continue
                }
                parsedUnits += (file to parsed.result.get())
            }
            if (allErrors.isNotEmpty()) {
                return@use PassResult(name, emptyList(), errors = allErrors, registeredRuleIds = registeredRuleIds)
            }
            for ((_, cu) in parsedUnits) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    Forge1192Listeners.registration(call)?.let { projectAddListeners.add(it) }
                }
            }
            for ((_, cu) in parsedUnits) {
                for (md in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
                    if (md.parameters.size == 1 && md.parameters[0].typeAsString.substringAfterLast('.') == "RegisterClientTooltipComponentFactoriesEvent") {
                        projectTooltipHandlers += md.nameAsString
                    }
                }
            }
            for ((_, cu) in parsedUnits) {
                for (md in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
                    if (md.parameters.size == 1 && md.parameters[0].typeAsString.substringAfterLast('.') == "RegisterClientTooltipComponentFactoriesEvent") {
                        val evName = md.parameters[0].nameAsString
                        for (mc in md.findAll(MethodCallExpr::class.java)) {
                            if (mc.arguments.size == 1 && mc.arguments[0].toString() == evName && mc.nameAsString in projectTooltipHandlers) {
                                projectDelegatedTooltipMethods += mc.nameAsString
                            }
                        }
                    }
                }
            }
            val pending = linkedMapOf<Path, String>()
            for ((file, cu) in parsedUnits) {
                val outcome = rewriteUnit(project.relativize(file), cu, sdkContext, projectAddListeners, projectTooltipHandlers, projectDelegatedTooltipMethods)
                allChanges += outcome.changes
                allRefusals += outcome.refusals
                if (apply && outcome.refusals.isEmpty() && outcome.updatedSource != null) {
                    pending[file] = outcome.updatedSource
                }
            }
            if (allErrors.isEmpty() && allRefusals.isEmpty()) {
                pending.forEach { (file, text) -> Files.writeString(file, text, UTF_8) }
                accepted += RULE_UNSUPPORTED_119_FEATURE
            } else {
                allChanges.clear()
            }
            PassResult(name, allChanges, allErrors, refusals = allRefusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
        }
    }
}
