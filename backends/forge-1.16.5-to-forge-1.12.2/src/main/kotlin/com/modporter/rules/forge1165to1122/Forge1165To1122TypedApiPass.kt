package com.modporter.rules.forge1165to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * AST-backed Java API backport pass for Forge 1.16.5 (MCP snapshot_20210309-1.16.5)
 * -> Forge 1.12.2 (MCP stable_39-1.12).
 *
 * Enforces strict ownership checks, rejects shadowed collisions, emits zero reflection,
 * and fails closed on 1.16.5 semantics with no lossless Forge 1.12.2 equivalent.
 */
internal class Forge1165To1122TypedApiPass(
    private val staging: Forge1165To1122StagedWorkspace? = null,
) : Pass {
    override val name = "Backport Forge 1.16.5 Java APIs to Forge 1.12.2"
    override val order = 20
    override val migratesBuildRoot = false
    override val registeredRuleIds = setOf(
        RULE_CLASS_RENAME,
        RULE_MOD_BOOTSTRAP,
        RULE_DEFERRED_REGISTER,
        RULE_PROPERTIES,
        RULE_API_CALLS,
        RULE_UNSUPPORTED_REFUSAL,
    )

    companion object {
        const val RULE_CLASS_RENAME = "forge1165-1122.class-rename"
        const val RULE_MOD_BOOTSTRAP = "forge1165-1122.mod-bootstrap"
        const val RULE_DEFERRED_REGISTER = "forge1165-1122.deferred-register"
        const val RULE_PROPERTIES = "forge1165-1122.block-item-properties"
        const val RULE_API_CALLS = "forge1165-1122.api-calls"
        const val RULE_UNSUPPORTED_REFUSAL = "forge1165-1122.unsupported-api-refusal"

        private const val CLASS_RENAMES_RESOURCE = "/routes/forge1165to1122/class-renames.tsv"

        private val unsupportedPrefixes: List<Pair<String, String>> = listOf(
            "com.mojang.brigadier." to "1.16.5 Brigadier commands have no lossless automatic Forge 1.12.2 ICommand equivalent",
            "com.mojang.serialization." to "1.16.5 DataFixerUpper Codecs have no Forge 1.12.2 equivalent",
            "net.minecraft.world.DimensionType" to "1.16.5 datapack DimensionType has no lossless automatic Forge 1.12.2 WorldProvider equivalent",
            "net.minecraft.world.gen.ChunkGenerator" to "1.16.5 ChunkGenerator has no lossless automatic Forge 1.12.2 IChunkGenerator equivalent",
            "net.minecraft.util.RegistryKey" to "1.16.5 RegistryKey has no lossless automatic Forge 1.12.2 equivalent",
            "net.minecraft.fluid.FlowingFluid" to "1.16.5 FlowingFluid / FluidState model has no lossless automatic Forge 1.12.2 BlockFluidClassic equivalent",
            "net.minecraftforge.fluids.ForgeFlowingFluid" to "1.16.5 ForgeFlowingFluid has no lossless automatic Forge 1.12.2 equivalent",
            "net.minecraft.block.IWaterLoggable" to "1.13+ IWaterLoggable waterlogging does not exist in Forge 1.12.2",
            "net.minecraftforge.common.ForgeConfigSpec" to "1.16.5 ForgeConfigSpec TOML config has no lossless automatic Forge 1.12.2 Configuration equivalent",
            "net.minecraftforge.fml.network.simple.SimpleChannel" to "1.16.5 SimpleChannel packet codecs require explicit Forge 1.12.2 IMessage contract proof",
            "net.minecraftforge.fml.network.PacketDistributor" to "1.16.5 PacketDistributor has no lossless automatic Forge 1.12.2 equivalent",
            "net.minecraft.network.PacketBuffer" to "1.16.5 PacketBuffer codec wiring requires explicit Forge 1.12.2 IMessage proof",
            "net.minecraftforge.common.loot.GlobalLootModifierSerializer" to "1.16.5 Global Loot Modifiers do not exist in Forge 1.12.2",
            "net.minecraftforge.common.loot.LootModifier" to "1.16.5 Global Loot Modifiers do not exist in Forge 1.12.2",
            "net.minecraft.tags." to "1.13+ datapack Tags have no lossless automatic Forge 1.12.2 OreDictionary equivalent",
            "net.minecraftforge.fml.InterModComms" to "1.16.5 lambda-based InterModComms has no lossless automatic Forge 1.12.2 FMLInterModComms equivalent",
            "net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent" to "1.16.5 InterModEnqueueEvent has no lossless automatic Forge 1.12.2 IMC equivalent",
            "net.minecraftforge.fml.event.lifecycle.InterModProcessEvent" to "1.16.5 InterModProcessEvent has no lossless automatic Forge 1.12.2 IMC equivalent",
            "net.minecraftforge.fml.ExtensionPoint" to "1.16.5 ExtensionPoint registration has no lossless automatic Forge 1.12.2 equivalent",
            "net.minecraftforge.fml.ModLoadingContext" to "1.16.5 ModLoadingContext has no lossless automatic Forge 1.12.2 equivalent",
            "net.minecraftforge.fml.network.FMLNetworkConstants" to "1.16.5 FMLNetworkConstants has no Forge 1.12.2 equivalent",
            "net.minecraft.util.math.EntityRayTraceResult" to "1.16.5 EntityRayTraceResult split from RayTraceResult requires explicit Forge 1.12.2 RayTraceResult rewrite",
            "net.minecraft.util.math.BlockRayTraceResult" to "1.16.5 BlockRayTraceResult split from RayTraceResult requires explicit Forge 1.12.2 RayTraceResult rewrite",
            "org.lwjgl.glfw." to "1.16.5 LWJGL 3 GLFW APIs do not exist in Forge 1.12.2 (LWJGL 2)",
            "org.spongepowered.asm.mixin." to "1.16.5 Sponge Mixin classes have no verified automatic Forge 1.12.2 backport",
            "net.minecraft.client.renderer.RenderType" to "1.15+ Blaze3D RenderType has no lossless automatic Forge 1.12.2 BlockRenderLayer equivalent",
            "net.minecraft.client.renderer.RenderTypeLookup" to "1.15+ RenderTypeLookup has no lossless automatic Forge 1.12.2 equivalent",
            "net.minecraft.fluid.Fluids" to "1.13+ vanilla Fluids registry has no lossless automatic Forge 1.12.2 FluidRegistry equivalent",
            "net.minecraft.fluid.FluidState" to "1.13+ FluidState has no Forge 1.12.2 equivalent",
            "net.minecraft.block.FlowingFluidBlock" to "1.13+ FlowingFluidBlock has no lossless 1-to-1 Forge 1.12.2 BlockLiquid mapping",
            "net.minecraft.item.SpawnEggItem" to "1.13+ per-entity SpawnEggItem has no lossless automatic Forge 1.12.2 ItemMonsterPlacer equivalent",
            "net.minecraft.entity.item.PaintingType" to "1.13+ PaintingType registry replaced Forge 1.12.2 closed enum EntityPainting.EnumArt",
            "net.minecraft.stats.Stats" to "1.16.5 Stats registry API has no lossless automatic Forge 1.12.2 StatList backport",
            "net.minecraft.data." to "1.13+ Minecraft data generators have no Forge 1.12.2 equivalent",
            "net.minecraftforge.fml.event.lifecycle.GatherDataEvent" to "1.14+ Forge GatherDataEvent has no Forge 1.12.2 equivalent",
            "net.minecraftforge.common.util.LazyOptional" to "1.13+ Forge LazyOptional capability wrapper has no direct Forge 1.12.2 equivalent",
            "net.minecraft.item.IArmorMaterial" to "1.13+ IArmorMaterial interface replaced Forge 1.12.2 EnumHelper.addArmorMaterial",
            "net.minecraft.util.text.Color" to "1.16+ RGB text Color has no Forge 1.12.2 TextFormatting equivalent",
            "net.minecraftforge.fml.loading." to "1.16.5 FML loading APIs (FMLEnvironment/FMLPaths) have no direct Forge 1.12.2 equivalent",
        )

        private val displayTestAllowedPrefixes: Set<String> = setOf(
            "net.minecraftforge.fml.ModLoadingContext",
            "net.minecraftforge.fml.ExtensionPoint",
            "net.minecraftforge.fml.network.FMLNetworkConstants",
        )

        private val renderSystemAllowedMethods: Map<String, Pair<String, Int>> = mapOf(
            "fogMode" to ("setFog" to 1),
            "fogDensity" to ("setFogDensity" to 1),
            "fogStart" to ("setFogStart" to 1),
            "fogEnd" to ("setFogEnd" to 1),
            "enableFog" to ("enableFog" to 0),
            "disableFog" to ("disableFog" to 0),
            "pushMatrix" to ("pushMatrix" to 0),
            "popMatrix" to ("popMatrix" to 0),
            "scalef" to ("scale" to 3),
            "scaled" to ("scale" to 3),
            "translatef" to ("translate" to 3),
            "translated" to ("translate" to 3),
            "rotatef" to ("rotate" to 4),
            "enableBlend" to ("enableBlend" to 0),
            "disableBlend" to ("disableBlend" to 0),
            "enableDepthTest" to ("enableDepth" to 0),
            "disableDepthTest" to ("disableDepth" to 0),
            "enableAlphaTest" to ("enableAlpha" to 0),
            "disableAlphaTest" to ("disableAlpha" to 0),
            "enableCull" to ("enableCull" to 0),
            "disableCull" to ("disableCull" to 0),
            "enableLighting" to ("enableLighting" to 0),
            "disableLighting" to ("disableLighting" to 0),
            "enableColorMaterial" to ("enableColorMaterial" to 0),
            "disableColorMaterial" to ("disableColorMaterial" to 0),
            "colorMaterial" to ("colorMaterial" to 2),
            "color4f" to ("color" to 4),
            "color3f" to ("color" to 3),
        )

        private val initGuiEventOwnedTypes: List<Pair<String, String>> = listOf(
            "GuiScreenEvent.InitGuiEvent" to "net.minecraftforge.client.event.GuiScreenEvent",
            "GuiScreenEvent.InitGuiEvent.Pre" to "net.minecraftforge.client.event.GuiScreenEvent",
            "GuiScreenEvent.InitGuiEvent.Post" to "net.minecraftforge.client.event.GuiScreenEvent",
            "InitGuiEvent" to "net.minecraftforge.client.event.GuiScreenEvent.InitGuiEvent",
            "InitGuiEvent.Pre" to "net.minecraftforge.client.event.GuiScreenEvent.InitGuiEvent",
            "InitGuiEvent.Post" to "net.minecraftforge.client.event.GuiScreenEvent.InitGuiEvent",
        )

        private val livingPotionMethodRenames: Map<String, String> = mapOf(
            "hasEffect" to "isPotionActive",
            "getEffect" to "getActivePotionEffect",
            "removeEffectNoUpdate" to "removeActivePotionEffect",
            "removeEffect" to "removePotionEffect",
            "addEffect" to "addPotionEffect",
            "getActiveEffects" to "getActivePotionEffects",
        )

        private val entityPosFieldRenames: Map<String, String> = mapOf(
            "getPosX" to "posX",
            "getPosY" to "posY",
            "getPosZ" to "posZ",
            "getX" to "posX",
            "getY" to "posY",
            "getZ" to "posZ",
        )

        private val livingOwnedTypes: List<Pair<String, String>> = listOf(
            "LivingEntity" to "net.minecraft.entity.LivingEntity",
            "MobEntity" to "net.minecraft.entity.MobEntity",
            "AnimalEntity" to "net.minecraft.entity.passive.AnimalEntity",
            "TameableEntity" to "net.minecraft.entity.passive.TameableEntity",
            "EntityTameable" to "net.minecraft.entity.passive.EntityTameable",
            "ChickenEntity" to "net.minecraft.entity.passive.ChickenEntity",
            "EntityChicken" to "net.minecraft.entity.passive.EntityChicken",
            "CowEntity" to "net.minecraft.entity.passive.CowEntity",
            "EntityCow" to "net.minecraft.entity.passive.EntityCow",
            "PigEntity" to "net.minecraft.entity.passive.PigEntity",
            "EntityPig" to "net.minecraft.entity.passive.EntityPig",
            "SheepEntity" to "net.minecraft.entity.passive.SheepEntity",
            "WolfEntity" to "net.minecraft.entity.passive.WolfEntity",
            "EntityWolf" to "net.minecraft.entity.passive.EntityWolf",
            "RabbitEntity" to "net.minecraft.entity.passive.RabbitEntity",
            "EntityRabbit" to "net.minecraft.entity.passive.EntityRabbit",
            "VillagerEntity" to "net.minecraft.entity.merchant.villager.VillagerEntity",
            "EntityVillager" to "net.minecraft.entity.passive.EntityVillager",
            "MonsterEntity" to "net.minecraft.entity.monster.MonsterEntity",
            "ZombieEntity" to "net.minecraft.entity.monster.ZombieEntity",
            "SkeletonEntity" to "net.minecraft.entity.monster.SkeletonEntity",
            "CreeperEntity" to "net.minecraft.entity.monster.CreeperEntity",
            "SpiderEntity" to "net.minecraft.entity.monster.SpiderEntity",
            "EndermanEntity" to "net.minecraft.entity.monster.EndermanEntity",
            "PlayerEntity" to "net.minecraft.entity.player.PlayerEntity",
            "ServerPlayerEntity" to "net.minecraft.entity.player.ServerPlayerEntity",
            "ClientPlayerEntity" to "net.minecraft.client.entity.player.ClientPlayerEntity",
            "AbstractClientPlayerEntity" to "net.minecraft.client.entity.player.AbstractClientPlayerEntity",
        )

        private val entityOwnedTypes: List<Pair<String, String>> =
            listOf(
                "Entity" to "net.minecraft.entity.Entity",
                "AbstractArrowEntity" to "net.minecraft.entity.projectile.AbstractArrowEntity",
                "EntityArrow" to "net.minecraft.entity.projectile.EntityArrow",
                "EnderDragonEntity" to "net.minecraft.entity.boss.dragon.EnderDragonEntity",
                "EntityDragon" to "net.minecraft.entity.boss.EntityDragon",
                "EnderCrystalEntity" to "net.minecraft.entity.item.EnderCrystalEntity",
                "EntityEnderCrystal" to "net.minecraft.entity.item.EntityEnderCrystal",
            ) + livingOwnedTypes

        private val worldOwnedTypes: List<Pair<String, String>> = listOf(
            "World" to "net.minecraft.world.World",
            "ServerWorld" to "net.minecraft.world.server.ServerWorld",
            "ClientWorld" to "net.minecraft.client.world.ClientWorld",
            "WorldServer" to "net.minecraft.world.WorldServer",
            "WorldClient" to "net.minecraft.client.multiplayer.WorldClient",
        )

        private val fmlGamePlayerEventSimpleNames: Set<String> = setOf(
            "PlayerLoggedInEvent",
            "PlayerLoggedOutEvent",
            "PlayerRespawnEvent",
            "PlayerChangedDimensionEvent",
            "ItemCraftedEvent",
            "ItemSmeltedEvent",
            "ItemPickupEvent",
        )

        private val textComponentOwnedTypes: List<Pair<String, String>> = listOf(
            "ITextComponent" to "net.minecraft.util.text.ITextComponent",
            "StringTextComponent" to "net.minecraft.util.text.StringTextComponent",
            "TranslationTextComponent" to "net.minecraft.util.text.TranslationTextComponent",
            "TextComponent" to "net.minecraft.util.text.TextComponent",
        )

        private val playerEventOwnedTypes: List<Pair<String, String>> = listOf(
            "PlayerEvent" to "net.minecraftforge.event.entity.player.PlayerEvent",
            "PlayerInteractEvent" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "PlayerInteractEvent.RightClickBlock" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "PlayerInteractEvent.LeftClickBlock" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "PlayerInteractEvent.RightClickItem" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "PlayerInteractEvent.EntityInteract" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "PlayerInteractEvent.EntityInteractSpecific" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "RightClickBlock" to "net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock",
            "LeftClickBlock" to "net.minecraftforge.event.entity.player.PlayerInteractEvent.LeftClickBlock",
            "RightClickItem" to "net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickItem",
            "AttackEntityEvent" to "net.minecraftforge.event.entity.player.AttackEntityEvent",
            "InputUpdateEvent" to "net.minecraftforge.client.event.InputUpdateEvent",
        )

        private val nbtMethodRenames: Map<String, String> = mapOf(
            "putString" to "setString",
            "putInt" to "setInteger",
            "putBoolean" to "setBoolean",
            "putDouble" to "setDouble",
            "putFloat" to "setFloat",
            "putLong" to "setLong",
            "putShort" to "setShort",
            "putByte" to "setByte",
            "putByteArray" to "setByteArray",
            "putIntArray" to "setIntArray",
            "put" to "setTag",
            "putUniqueId" to "setUniqueId",
            "getInt" to "getInteger",
            "getCompound" to "getCompoundTag",
            "getList" to "getTagList",
            "contains" to "hasKey",
            "remove" to "removeTag",
        )

        private val serverLifecycleSimpleNames = setOf(
            "FMLServerAboutToStartEvent",
            "FMLServerStartingEvent",
            "FMLServerStartedEvent",
            "FMLServerStoppingEvent",
            "FMLServerStoppedEvent",
        )

        private val classRenames: Map<String, String> by lazy { loadClassRenames() }

        internal fun loadClassRenames(): Map<String, String> {
            val stream = Forge1165To1122TypedApiPass::class.java.getResourceAsStream(CLASS_RENAMES_RESOURCE)
                ?: error("Missing resource $CLASS_RENAMES_RESOURCE")
            val map = linkedMapOf<String, String>()
            val seenTargets = hashSetOf<String>()
            stream.bufferedReader(UTF_8).useLines { lines ->
                lines.forEach { raw ->
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) return@forEach
                    val parts = line.split('\t')
                    require(parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                        "Invalid rename row in $CLASS_RENAMES_RESOURCE: $raw"
                    }
                    val src = parts[0].trim()
                    val dst = parts[1].trim()
                    require(src !in map) { "Duplicate source class in $CLASS_RENAMES_RESOURCE: $src" }
                    require(dst !in seenTargets) { "Non-injective target class in $CLASS_RENAMES_RESOURCE: $dst" }
                    map[src] = dst
                    seenTargets += dst
                }
            }
            return map
        }
    }

    private data class OffsetEdit(val start: Int, val end: Int, val replacement: String)

    private data class DeferredFieldInfo(
        val ownerPackage: String,
        val ownerClass: String,
        val fieldName: String,
        val registryKind: String, // "BLOCK" or "ITEM"
        val valueType: String,
        val regName: String,
        val modIdExpr: String,
        val supplierExpr: String,
    ) {
        val ownerFqn: String get() = if (ownerPackage.isEmpty()) ownerClass else "$ownerPackage.$ownerClass"
    }

    private val parser = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1)
    )

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private val workspace = staging ?: Forge1165To1122StagedWorkspace()

    private fun run(project: Path, apply: Boolean): PassResult = try {
        workspace.bind(project, reset = staging == null)
        inspect(project, apply)
    } catch (error: IllegalArgumentException) {
        workspace.markFailed()
        PassResult(name, emptyList(), listOf("$name: ${error.message}"))
    }

    private fun inspect(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val javaRoot = workspace.resolve("src/main/java")
        if (!javaRoot.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())

        val javaFiles = Files.walk(javaRoot).use { s ->
            s.filter { workspace.checked(it).isRegularFile(NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }
                .sorted()
                .toList()
        }
        if (javaFiles.isEmpty()) return PassResult(name, emptyList())

        val modMeta = loadProvenModInfo()
        val changes = mutableListOf<Change>()
        val shimSources = javaFiles.mapNotNull { file ->
            verifiedForwardShim(javaRoot, file, requireNotNull(workspace.readInput(file)))?.let { file to it }
        }.toMap()
        val shimCandidates = shimSources.keys
        val nonShimFiles = javaFiles.filter { it !in shimCandidates }
        val nonShimTexts = nonShimFiles.associateWith { requireNotNull(workspace.readInput(it)) }
        val nonShimRestored = nonShimTexts.mapValues { (_, txt) -> stripNativeRestorableShimRefs(txt) }
        val deadShimFiles = shimCandidates.filter { shim ->
            val simpleName = shim.fileName.toString().removeSuffix(".java")
            val refRegex = Regex("""\b${Regex.escape(simpleName)}\b""")
            nonShimRestored.values.none { refRegex.containsMatchIn(it) }
        }.toSet()
        val liveShimFiles = shimCandidates.filter { it !in deadShimFiles }
        if (liveShimFiles.isNotEmpty()) {
            val shimErrors = liveShimFiles.map { live ->
                "${project.relativize(live)}: Forward-route compatibility shim '${live.fileName}' still has un-restored references and cannot be backported to Forge 1.12.2"
            }
            workspace.markFailed()
            return PassResult(name, emptyList(), shimErrors)
        }
        for (dead in deadShimFiles) {
            val before = shimSources.getValue(dead)
            changes += Change(
                dead,
                1,
                "Prune unreferenced forward-route compatibility shim ${dead.fileName}",
                before,
                "",
                Confidence.HIGH,
                RULE_API_CALLS,
            )
        }

        val activeJavaFiles = javaFiles.filter { it !in deadShimFiles }
        val parsed = linkedMapOf<Path, Pair<String, CompilationUnit>>()
        val errors = mutableListOf<String>()
        for (file in activeJavaFiles) {
            val text = nonShimTexts[file] ?: requireNotNull(workspace.readInput(file))
            val res = parser.parse(text)
            if (!res.isSuccessful || !res.result.isPresent) {
                errors += "${project.relativize(file)}: Failed to parse Java source: ${res.problems.firstOrNull()?.message}"
                continue
            }
            parsed[file] = text to res.result.get()
        }
        if (errors.isNotEmpty()) {
            workspace.markFailed()
            return PassResult(name, emptyList(), errors)
        }

        // Pre-scan all RegistryObject fields across project keyed strictly by (ownerFqn, fieldName)
        val globalRegistryObjects = linkedMapOf<Pair<String, String>, DeferredFieldInfo>()
        for ((file, pair) in parsed) {
            val (_, cu) = pair
            try {
                collectDeferredRegistrations(cu, modMeta).forEach { info ->
                    globalRegistryObjects[info.ownerFqn to info.fieldName] = info
                }
            } catch (e: IllegalArgumentException) {
                errors += "${project.relativize(file)}: ${e.message}"
            }
        }
        if (errors.isNotEmpty()) {
            workspace.markFailed()
            return PassResult(name, emptyList(), errors)
        }

        // Pre-scan proven proxy / helper lifecycle phase mappings from @Mod unwrapped lifecycle handlers
        val provenLifecycleHelpers = try {
            collectProvenProxyLifecyclePhases(parsed)
        } catch (e: IllegalArgumentException) {
            workspace.markFailed()
            return PassResult(name, emptyList(), listOf("Lifecycle analysis: " + e.message))
        }

        val deadShimSimpleNames = deadShimFiles.map { it.fileName.toString().removeSuffix(".java") }.toSet()
        val generatedBridgeTypes = deadShimFiles.map { path ->
            javaRoot.relativize(path).joinToString(".").removeSuffix(".java")
        }.toSet()
        val pendingWrites = mutableListOf<Pair<Path, String>>()
        for ((file, pair) in parsed) {
            val (source, cu) = pair
            try {
                val rewritten = rewriteUnit(source, cu, modMeta, globalRegistryObjects, deadShimSimpleNames, provenLifecycleHelpers, generatedBridgeTypes)
                if (deadShimSimpleNames.isNotEmpty() && deadShimSimpleNames.any { it in rewritten }) {
                    val reparsed = parser.parse(rewritten)
                    require(reparsed.isSuccessful && reparsed.result.isPresent) { "Cannot prove shim removal in invalid Java" }
                    val residual = reparsed.result.get().findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                        .firstOrNull { name ->
                            if (name.identifier !in deadShimSimpleNames) return@firstOrNull false
                            val owner = when (val node = name.parentNode.orElse(null)) {
                                is FieldAccessExpr -> node.toString()
                                is ClassOrInterfaceType -> node.nameWithScope
                                else -> name.identifier
                            }
                            // An explicitly qualified vendor owner is independent of the generated class.
                            owner == name.identifier || owner in generatedBridgeTypes
                        }?.identifier
                    if (residual != null) {
                        throw IllegalArgumentException(
                            "Residual reference to pruned forward-route compatibility shim '$residual' cannot be losslessly restored to Forge 1.12.2"
                        )
                    }
                }
                if (rewritten != source) {
                    val filename = file.fileName.toString()
                    require(!filename.startsWith("ModporterLegacy") && filename != "ModporterModBusRegistrations.java") {
                        "Cannot change an unverified forward helper: $filename"
                    }
                    pendingWrites += file to rewritten
                    changes += Change(
                        file,
                        1,
                        "Backport Forge 1.16.5 Java APIs to Forge 1.12.2",
                        source,
                        rewritten,
                        Confidence.HIGH,
                        RULE_API_CALLS,
                    )
                }
            } catch (e: IllegalArgumentException) {
                errors += "${project.relativize(file)}: ${e.message}"
            }
        }
        if (errors.isNotEmpty()) {
            workspace.markFailed()
            return PassResult(name, emptyList(), errors)
        }

        if (apply) {
            for (dead in deadShimFiles) workspace.stageShimDelete(dead, shimSources.getValue(dead))
            for ((file, rewritten) in pendingWrites) workspace.stageWrite(file, rewritten)
            if (staging == null) workspace.commitIfClean()
        }

        return PassResult(name, if (apply && staging != null) workspace.defer(changes) else changes, errors)
    }

    private fun loadProvenModInfo(): Forge1165ModInfo? {
        val toml = workspace.resolve("src/main/resources/META-INF/mods.toml")
        val tomlText = workspace.readCurrentText(toml)
        if (tomlText != null) {
            return Forge1165To1122MetadataPass.parseModsToml(workspace, tomlText)
        }
        val mcmod = workspace.resolve("src/main/resources/mcmod.info")
        val mcmodText = workspace.readCurrentText(mcmod)
        if (mcmodText != null) {
            val obj = requireNotNull(Json.parseToJsonElement(mcmodText).jsonArray.singleOrNull()) {
                "Expected a single mcmod.info entry"
            }.jsonObject
            fun field(key: String): String {
                val value = requireNotNull(obj[key]).jsonPrimitive
                require(value.isString) { "Expected a string for mcmod.info $key" }
                return value.content
            }
            return Forge1165ModInfo(
                modId = field("modid"),
                displayName = field("name"),
                version = field("version"),
                description = obj["description"]?.jsonPrimitive?.content.orEmpty(),
                authors = emptyList(),
                credits = "",
                url = "",
                license = "",
            )
        }
        return null
    }

    private fun collectDeferredRegistrations(
        cu: CompilationUnit,
        modMeta: Forge1165ModInfo?,
    ): List<DeferredFieldInfo> {
        val hasDeferredImport = cu.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraftforge.registries.DeferredRegister"
        }
        if (!hasDeferredImport && cu.findAll(ClassOrInterfaceType::class.java).none {
                it.nameWithScope == "net.minecraftforge.registries.DeferredRegister"
            }
        ) {
            return emptyList()
        }
        val found = mutableListOf<DeferredFieldInfo>()
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            // Map fieldName -> (registryKind, modIdExpr)
            val registries = linkedMapOf<String, Pair<String, String>>()
            for (field in cls.fields) {
                for (v in field.variables) {
                    val tStr = v.typeAsString
                    if (!tStr.startsWith("DeferredRegister<") && !tStr.startsWith("net.minecraftforge.registries.DeferredRegister<")) {
                        continue
                    }
                    val init = v.initializer.orElse(null) as? MethodCallExpr
                        ?: throw IllegalArgumentException("DeferredRegister field '${v.nameAsString}' requires a static DeferredRegister.create(...) initializer")
                    require(init.nameAsString == "create" && init.arguments.size == 2) {
                        "Unsupported DeferredRegister initializer on '${v.nameAsString}': $init"
                    }
                    val regArg = init.getArgument(0).toString()
                    val kind = when {
                        regArg == "ForgeRegistries.BLOCKS" || regArg.endsWith(".ForgeRegistries.BLOCKS") -> "BLOCK"
                        regArg == "ForgeRegistries.ITEMS" || regArg.endsWith(".ForgeRegistries.ITEMS") -> "ITEM"
                        regArg == "ForgeRegistries.POTIONS" || regArg.endsWith(".ForgeRegistries.POTIONS") -> "POTION"
                        regArg == "ForgeRegistries.SOUND_EVENTS" || regArg.endsWith(".ForgeRegistries.SOUND_EVENTS") -> "SOUND_EVENT"
                        else -> throw IllegalArgumentException(
                            "DeferredRegister for registry '$regArg' has no verified Forge 1.12.2 automatic lowering (only BLOCKS, ITEMS, POTIONS, and SOUND_EVENTS supported)"
                        )
                    }
                    registries[v.nameAsString] = kind to init.getArgument(1).toString()
                }
            }
            for (field in cls.fields) {
                for (v in field.variables) {
                    val t = v.type as? ClassOrInterfaceType ?: continue
                    if (t.nameAsString != "RegistryObject") continue
                    val typeArgs = t.typeArguments.orElse(null)
                        ?: throw IllegalArgumentException("Raw RegistryObject '${v.nameAsString}' is unsupported")
                    val valueType = typeArgs.singleOrNull()?.toString()
                        ?: throw IllegalArgumentException("Invalid RegistryObject type argument on '${v.nameAsString}'")
                    val init = v.initializer.orElse(null) as? MethodCallExpr
                        ?: throw IllegalArgumentException("RegistryObject '${v.nameAsString}' requires direct .register(...) initializer")
                    require(init.nameAsString == "register" && init.arguments.size == 2) {
                        "Unsupported RegistryObject initializer on '${v.nameAsString}'"
                    }
                    val regField = init.scope.orElse(null)?.toString()
                    val (kind, modIdExpr) = registries[regField]
                        ?: throw IllegalArgumentException("RegistryObject '${v.nameAsString}' references unproven DeferredRegister '$regField'")
                    val regNameLit = init.getArgument(0) as? StringLiteralExpr
                        ?: throw IllegalArgumentException("RegistryObject '${v.nameAsString}' requires a string literal registry name")
                    val supplier = init.getArgument(1) as? LambdaExpr
                        ?: throw IllegalArgumentException("RegistryObject '${v.nameAsString}' requires a no-arg lambda supplier () -> ...")
                    require(supplier.parameters.isEmpty()) {
                        "RegistryObject '${v.nameAsString}' supplier lambda must take 0 parameters"
                    }
                    val supplierExpr = when (val body = supplier.body) {
                        is ExpressionStmt -> body.expression.toString()
                        is BlockStmt -> {
                            val ret = body.statements.singleOrNull() as? ReturnStmt
                                ?: throw IllegalArgumentException("RegistryObject '${v.nameAsString}' block supplier must be a single return expression")
                            ret.expression.orElseThrow().toString()
                        }
                        else -> throw IllegalArgumentException("Unsupported RegistryObject supplier body on '${v.nameAsString}'")
                    }
                    val resolvedModId = if (modIdExpr.isNotBlank()) {
                        modIdExpr
                    } else {
                        val provenId = modMeta?.modId?.takeIf { it.isNotBlank() }
                            ?: throw IllegalArgumentException(
                                "RegistryObject '${v.nameAsString}' has blank DeferredRegister modId and no proven mods.toml/mcmod.info modId"
                            )
                        "\"$provenId\""
                    }
                    val ownerPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                    found += DeferredFieldInfo(
                        ownerPackage = ownerPkg,
                        ownerClass = cls.nameAsString,
                        fieldName = v.nameAsString,
                        registryKind = kind,
                        valueType = valueType,
                        regName = regNameLit.asString(),
                        modIdExpr = resolvedModId,
                        supplierExpr = supplierExpr,
                    )
                }
            }
        }
        return found
    }

    private fun rewriteUnit(
        source: String,
        unit: CompilationUnit,
        modMeta: Forge1165ModInfo?,
        globalRegistryObjects: Map<Pair<String, String>, DeferredFieldInfo>,
        deadShimSimpleNames: Set<String>,
        provenLifecycleHelpers: Map<Pair<String, String>, String>,
        generatedBridgeTypes: Set<String>,
    ): String {
        val lineStarts = computeLineStarts(source)
        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            val s = lineStarts[r.begin.line - 1] + r.begin.column - 1
            val e = lineStarts[r.end.line - 1] + r.end.column
            return s to e
        }

        val importsBySimple = linkedMapOf<String, String>()
        val wildcardPackages = mutableSetOf<String>()
        for (imp in unit.imports) {
            if (imp.isStatic) continue
            if (imp.isAsterisk) {
                wildcardPackages += imp.nameAsString
            } else {
                val fqn = imp.nameAsString
                importsBySimple[fqn.substringAfterLast('.')] = fqn
            }
        }

        // 1. Fail-closed checks for unsupported 1.16.5 APIs (imports, wildcard simple names, FQN types, annotations, static calls/fields)
        val declaredClassNames = unit.findAll(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.toSet()
        val hasModImportEarly = importsBySimple["Mod"] == "net.minecraftforge.fml.common.Mod"
        val modClasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.annotations.any { it.nameAsString == "net.minecraftforge.fml.common.Mod" || (hasModImportEarly && it.nameAsString == "Mod") }
        }.toSet()
        // Map each forward-route lifecycle wrapper method to its exact user `innerTry.tryBlock`:
        // - ModLoadingContext is exempted ONLY in the generated wrapper scaffolding OUTSIDE `innerTry.tryBlock`
        // - net.minecraftforge.fml.loading. is exempted ONLY on exact `FMLPaths.CONFIGDIR.get().toFile()` calls inside `innerTry.tryBlock`
        val forwardLifecycleWrappers = java.util.IdentityHashMap<MethodDeclaration, BlockStmt>()
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            val body = m.body.orElse(null) ?: continue
            val innerTry = extractForwardLifecycleTryBlock(body) ?: continue
            forwardLifecycleWrappers[m] = innerTry
        }
        val provenPreInitHelperMethods = linkedMapOf<MethodDeclaration, String>()
        val hasCommonSetupImportEarly = importsBySimple["FMLCommonSetupEvent"] == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent"
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls in modClasses) continue
            val clsFqn = cls.fullyQualifiedName.orElse("")
            for (m in cls.methods) {
                val p0 = m.parameters.singleOrNull() ?: continue
                val pt = p0.typeAsString
                val isCs = (hasCommonSetupImportEarly && pt == "FMLCommonSetupEvent") ||
                    pt == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent"
                if (!isCs) continue
                val hasSub = m.annotations.any { it.nameAsString.endsWith("SubscribeEvent") }
                if (!hasSub && provenLifecycleHelpers[clsFqn to m.nameAsString] == "FMLPreInitializationEvent") {
                    provenPreInitHelperMethods[m] = p0.nameAsString
                }
            }
        }
        fun isDescendantOf(node: Node, ancestor: Node): Boolean {
            var cur: Node? = node
            while (cur != null) {
                if (cur === ancestor) return true
                cur = cur.parentNode.orElse(null)
            }
            return false
        }
        // Strictly recognize Forge 1.16.5 one-side-optional DISPLAYTEST boilerplate inside @Mod constructors:
        // `ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST, () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (a, b) -> true));`
        // Maps 1-to-1 to Forge 1.12.2 `@Mod(..., acceptableRemoteVersions = "*")`.
        fun unwrapLambdaExpr(lam: LambdaExpr): Expression? {
            val body = lam.body
            if (body is ExpressionStmt) return body.expression
            if (body is BlockStmt && body.statements.size == 1 && body.statements[0] is ReturnStmt) {
                return (body.statements[0] as ReturnStmt).expression.orElse(null)
            }
            return null
        }
        fun isOwnedStaticTarget(expr: Expression?, simple: String, fqn: String): Boolean {
            val s = expr?.toString() ?: return false
            return s == fqn || (importsBySimple[simple] == fqn && s == simple)
        }
        fun isDisplayTestIgnoreServerOnlyStmt(stmt: ExpressionStmt): Boolean {
            val mc = stmt.expression as? MethodCallExpr ?: return false
            if (mc.nameAsString != "registerExtensionPoint" || mc.arguments.size != 2) return false
            val getCall = mc.scope.orElse(null) as? MethodCallExpr ?: return false
            if (getCall.nameAsString != "get" || getCall.arguments.isNotEmpty()) return false
            if (!isOwnedStaticTarget(getCall.scope.orElse(null), "ModLoadingContext", "net.minecraftforge.fml.ModLoadingContext")) return false
            val arg0 = mc.getArgument(0) as? FieldAccessExpr ?: return false
            if (arg0.nameAsString != "DISPLAYTEST") return false
            if (!isOwnedStaticTarget(arg0.scope, "ExtensionPoint", "net.minecraftforge.fml.ExtensionPoint")) return false
            val outerLam = mc.getArgument(1) as? LambdaExpr ?: return false
            if (outerLam.parameters.isNotEmpty()) return false
            val pairCall = unwrapLambdaExpr(outerLam) as? MethodCallExpr ?: return false
            if (pairCall.nameAsString != "of" || pairCall.arguments.size != 2) return false
            if (!isOwnedStaticTarget(pairCall.scope.orElse(null), "Pair", "org.apache.commons.lang3.tuple.Pair")) return false
            val verLam = pairCall.getArgument(0) as? LambdaExpr ?: return false
            if (verLam.parameters.isNotEmpty()) return false
            val verExpr = unwrapLambdaExpr(verLam) as? FieldAccessExpr ?: return false
            if (verExpr.nameAsString != "IGNORESERVERONLY") return false
            if (!isOwnedStaticTarget(verExpr.scope, "FMLNetworkConstants", "net.minecraftforge.fml.network.FMLNetworkConstants")) return false
            val predLam = pairCall.getArgument(1) as? LambdaExpr ?: return false
            if (predLam.parameters.size != 2) return false
            val predExpr = unwrapLambdaExpr(predLam) as? BooleanLiteralExpr ?: return false
            return predExpr.value
        }
        val displayTestStmtsByClass = linkedMapOf<ClassOrInterfaceDeclaration, List<ExpressionStmt>>()
        val allDisplayTestStmts = mutableListOf<ExpressionStmt>()
        for (cls in modClasses) {
            val matchedStmts = cls.constructors.flatMap { ctor ->
                ctor.body.statements.filterIsInstance<ExpressionStmt>().filter { isDisplayTestIgnoreServerOnlyStmt(it) }
            }
            if (matchedStmts.isNotEmpty()) {
                displayTestStmtsByClass[cls] = matchedStmts
                allDisplayTestStmts += matchedStmts
            }
        }
        fun isInsideDisplayTestStmt(node: Node): Boolean = allDisplayTestStmts.any { isDescendantOf(node, it) }
        fun isExactFmlPathsConfigDirToFile(node: Node): Boolean {
            var cur: Node = node
            while (cur is FieldAccessExpr || cur is NameExpr) {
                val p = cur.parentNode.orElse(null) ?: break
                if (p is MethodCallExpr && p.scope.orElse(null) === cur) {
                    if (p.nameAsString == "get" && p.arguments.isEmpty() &&
                        cur.toString() == "net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR"
                    ) {
                        val outer = p.parentNode.orElse(null) as? MethodCallExpr ?: return false
                        return outer.scope.orElse(null) === p && outer.nameAsString == "toFile" && outer.arguments.isEmpty()
                    }
                    return false
                }
                cur = p
            }
            return false
        }
        fun isAllowedForwardWrapperNode(prefix: String, node: Node): Boolean {
            if (prefix in displayTestAllowedPrefixes && isInsideDisplayTestStmt(node)) return true
            val m = node.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            if (prefix == "net.minecraftforge.fml.loading." && m in provenPreInitHelperMethods && isExactFmlPathsConfigDirToFile(node)) {
                return true
            }
            val innerTry = forwardLifecycleWrappers[m] ?: return false
            val inUserBody = isDescendantOf(node, innerTry)
            return when (prefix) {
                "net.minecraftforge.fml.ModLoadingContext" -> !inUserBody
                "net.minecraftforge.fml.loading." -> inUserBody && isExactFmlPathsConfigDirToFile(node)
                else -> false
            }
        }
        fun allSimpleRefsInsideDisplayTest(simpleName: String, prefix: String): Boolean {
            if (allDisplayTestStmts.isEmpty()) return false
            val badName = unit.findAll(NameExpr::class.java).any {
                it.nameAsString == simpleName && !isInsideDisplayTestStmt(it) && !isAllowedForwardWrapperNode(prefix, it)
            }
            if (badName) return false
            val badType = unit.findAll(ClassOrInterfaceType::class.java).any {
                it.nameAsString == simpleName && !isInsideDisplayTestStmt(it) && !isAllowedForwardWrapperNode(prefix, it)
            }
            return !badType
        }
        fun matchUnsupportedFqn(candidate: String): Pair<String, String>? {
            for (pair in unsupportedPrefixes) {
                val prefix = pair.first
                if (prefix.endsWith(".")) {
                    if (candidate.startsWith(prefix)) return pair
                } else {
                    if (candidate == prefix || candidate.startsWith("$prefix.")) return pair
                }
            }
            return null
        }
        val wildcardUnsupportedSimpleNames = linkedMapOf<String, Pair<String, String>>()
        for ((prefix, reason) in unsupportedPrefixes) {
            if (!prefix.endsWith(".")) {
                val pkg = prefix.substringBeforeLast('.', "")
                val simple = prefix.substringAfterLast('.')
                if (pkg in wildcardPackages && simple !in importsBySimple && simple !in declaredClassNames) {
                    wildcardUnsupportedSimpleNames[simple] = prefix to reason
                }
            }
        }
        for (imp in unit.imports) {
            val fqn = imp.nameAsString
            if (imp.isAsterisk && fqn == "com.mojang.blaze3d.systems") {
                throw IllegalArgumentException("1.15+ Blaze3D wildcard import com.mojang.blaze3d.systems.* has no verified Forge 1.12.2 backport")
            }
            for ((prefix, reason) in unsupportedPrefixes) {
                if (fqn == prefix || fqn.startsWith(prefix) || (prefix.endsWith(".") && "$fqn." == prefix)) {
                    if (!imp.isStatic && !imp.isAsterisk && fqn in displayTestAllowedPrefixes &&
                        allSimpleRefsInsideDisplayTest(fqn.substringAfterLast('.'), prefix)
                    ) {
                        continue
                    }
                    throw IllegalArgumentException("$reason (imported: $fqn)")
                }
            }
        }
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            val full = t.nameWithScope
            if ('.' in full) {
                val matched = matchUnsupportedFqn(full)
                if (matched != null) {
                    if (isAllowedForwardWrapperNode(matched.first, t)) continue
                    throw IllegalArgumentException("${matched.second} (referenced: $full)")
                }
            } else {
                val wc = wildcardUnsupportedSimpleNames[full]
                if (wc != null) {
                    throw IllegalArgumentException("${wc.second} (wildcard-imported: ${wc.first})")
                }
            }
        }
        for (ann in unit.findAll(AnnotationExpr::class.java)) {
            val annName = ann.nameAsString
            if ('.' in annName) {
                val matched = matchUnsupportedFqn(annName)
                if (matched != null) {
                    throw IllegalArgumentException("${matched.second} (annotated: @$annName)")
                }
            } else {
                val wc = wildcardUnsupportedSimpleNames[annName]
                if (wc != null) {
                    throw IllegalArgumentException("${wc.second} (wildcard-annotated: @${wc.first})")
                }
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val full = fa.toString()
            val matched = matchUnsupportedFqn(full)
            if (matched != null) {
                if (isAllowedForwardWrapperNode(matched.first, fa)) continue
                throw IllegalArgumentException("${matched.second} (referenced: $full)")
            }
            if (fa.nameAsString == "COPY_TO_CLIPBOARD" &&
                (full == "ClickEvent.Action.COPY_TO_CLIPBOARD" ||
                    full == "net.minecraft.util.text.event.ClickEvent.Action.COPY_TO_CLIPBOARD") &&
                (importsBySimple["ClickEvent"] == "net.minecraft.util.text.event.ClickEvent" ||
                    "net.minecraft.util.text.event" in wildcardPackages ||
                    full.startsWith("net.minecraft.util.text.event."))
            ) {
                throw IllegalArgumentException("1.15+ ClickEvent.Action.COPY_TO_CLIPBOARD does not exist in Minecraft 1.12.2")
            }
        }
        for (ne in unit.findAll(NameExpr::class.java)) {
            val wc = wildcardUnsupportedSimpleNames[ne.nameAsString] ?: continue
            val parent = ne.parentNode.orElse(null)
            val isQualifier = (parent is FieldAccessExpr && parent.scope === ne) ||
                (parent is MethodCallExpr && parent.scope.orElse(null) === ne)
            if (isQualifier) {
                throw IllegalArgumentException("${wc.second} (wildcard-referenced: ${wc.first})")
            }
        }

        // 2. Shadowed class collision detection: refuse if CU declares a class with the same simple name as a renamed import
        for ((simple, fqn) in importsBySimple) {
            if (fqn in classRenames && simple in declaredClassNames) {
                throw IllegalArgumentException(
                    "Local class '$simple' shadows renamed Minecraft/Forge type '$fqn'; refusing ambiguous rewrite"
                )
            }
        }

        // Verify ownership helper
        fun ownedFqn(simple: String): String? = importsBySimple[simple]
        fun isOwned(simple: String, expectedFqn: String): Boolean = ownedFqn(simple) == expectedFqn

        fun isGeneratedBridge(scope: String, simple: String): Boolean {
            if (scope.substringAfterLast('.') != simple) return false
            val qualified = if (scope != simple) scope else importsBySimple[simple]
                ?: unit.packageDeclaration.map { it.nameAsString + "." + simple }.orElse(simple)
            return qualified in generatedBridgeTypes && (scope != simple || simple !in declaredClassNames)
        }

        fun generatedMember(full: String, owner: String, member: String): Boolean =
            full.endsWith(".$member") && isGeneratedBridge(full.removeSuffix(".$member"), owner)

        fun generatedAxis(expr: Expression): Boolean = expr.findAll(FieldAccessExpr::class.java).any {
            generatedMember(it.toString(), "ModporterLegacyBlockEnums", "BlockLogEnumAxis")
        }

        val edits = mutableListOf<OffsetEdit>()
        val extraImports = linkedSetOf<String>()
        val removedImports = mutableSetOf<String>()

        fun addEdit(start: Int, end: Int, replacement: String) {
            edits += OffsetEdit(start, end, replacement)
        }

        fun removeImport(fqn: String) {
            removedImports += fqn
        }

        val hasModImport = hasModImportEarly
        val hasCommonSetupImport = isOwned("FMLCommonSetupEvent", "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent")
        val hasClientSetupImport = isOwned("FMLClientSetupEvent", "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent")
        val hasJavaFmlCtx = isOwned("FMLJavaModLoadingContext", "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
        val hasIEventBus = isOwned("IEventBus", "net.minecraftforge.eventbus.api.IEventBus")
        val hasServerLifecycleHooks = isOwned("ServerLifecycleHooks", "net.minecraftforge.fml.server.ServerLifecycleHooks")
        val hasUtilImport = isOwned("Util", "net.minecraft.util.Util")

        // Fail closed if FMLCommonSetupEvent / FMLClientSetupEvent / Server lifecycle events appear outside a @Mod class,
        // unless proven to be a proxy / lifecycle helper called uniquely from a @Mod unwrapped forward lifecycle handler.
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls in modClasses) continue
            val clsFqn = cls.fullyQualifiedName.orElse("")
            for (m in cls.methods) {
                for (p in m.parameters) {
                    val pt = p.typeAsString
                    if ((hasCommonSetupImport && pt == "FMLCommonSetupEvent") ||
                        pt == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent"
                    ) {
                        val hasSub = m.annotations.any { it.nameAsString.endsWith("SubscribeEvent") }
                        val phase = if (!hasSub && m.parameters.size == 1) provenLifecycleHelpers[clsFqn to m.nameAsString] else null
                        if (phase != null && phase != "CONFLICT") {
                            val (ts, te) = bounds(p.type)
                            addEdit(ts, te, phase)
                            extraImports += "net.minecraftforge.fml.common.event.$phase"
                            if (hasCommonSetupImport) removeImport("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent")
                            continue
                        }
                        if (phase == "CONFLICT") {
                            throw IllegalArgumentException("FMLCommonSetupEvent helper '${cls.nameAsString}.${m.nameAsString}' is invoked from conflicting Forge lifecycle phases")
                        }
                        throw IllegalArgumentException("FMLCommonSetupEvent outside @Mod class '${cls.nameAsString}' cannot be promoted to @Mod.EventHandler")
                    }
                    if ((hasClientSetupImport && pt == "FMLClientSetupEvent") ||
                        pt == "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"
                    ) {
                        throw IllegalArgumentException("FMLClientSetupEvent outside @Mod class '${cls.nameAsString}' cannot be promoted to @Mod.EventHandler")
                    }
                    val pFqn = ownedFqn(pt) ?: pt
                    if (pFqn.startsWith("net.minecraftforge.fml.event.server.FMLServer")) {
                        throw IllegalArgumentException("Server lifecycle event '$pt' outside @Mod class '${cls.nameAsString}' requires @Mod.EventHandler on @Mod class in Forge 1.12.2")
                    }
                }
            }
        }
        for (inner in forwardLifecycleWrappers.values) {
            for (call in inner.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "toFile" || call.arguments.isNotEmpty()) continue
                val get = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (get.nameAsString == "get" && get.arguments.isEmpty() &&
                    get.scope.orElse(null)?.toString() == "net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR"
                ) {
                    val (start, end) = bounds(call)
                    addEdit(start, end, "net.minecraftforge.fml.common.Loader.instance().getConfigDir()")
                }
            }
        }
        // Rewrite exact `FMLPaths.CONFIGDIR.get().toFile()` inside proven preInit helper methods
        for ((m, evParam) in provenPreInitHelperMethods) {
            for (mc in m.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString == "toFile" && mc.arguments.isEmpty()) {
                    val sc = mc.scope.orElse(null) as? MethodCallExpr
                    if (sc != null && sc.nameAsString == "get" && sc.arguments.isEmpty() &&
                        sc.scope.map { it.toString() == "net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR" }.orElse(false)
                    ) {
                        val (ms, me) = bounds(mc)
                        addEdit(ms, me, "$evParam.getModConfigurationDirectory()")
                    }
                }
            }
        }

        // 3. @Mod class bootstrap rewrite
        for (cls in modClasses) {
            val clsDisplayTestStmts = displayTestStmtsByClass[cls].orEmpty()
            val modAnn = cls.annotations.first {
                it.nameAsString == "net.minecraftforge.fml.common.Mod" || (hasModImport && it.nameAsString == "Mod")
            }
            val remoteAttr = if (clsDisplayTestStmts.isNotEmpty()) ", acceptableRemoteVersions = \"*\"" else ""
            if (modAnn is SingleMemberAnnotationExpr) {
                require(modMeta != null) {
                    "@Mod(${modAnn.memberValue}) requires proven name and version from META-INF/mods.toml or mcmod.info"
                }
                val (as_, ae) = bounds(modAnn)
                val buildToken = Regex("""@[A-Za-z_][A-Za-z0-9_]*@""")
                val idExpr = modAnn.memberValue
                val idConstant = when (idExpr) {
                    is NameExpr -> idExpr.nameAsString
                    is FieldAccessExpr -> idExpr.nameAsString.takeIf { idExpr.scope.toString() == cls.nameAsString }
                    else -> null
                }
                val idValue = if (idConstant != null) {
                    cls.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == idConstant }?.initializer?.orElse(null)
                } else idExpr
                require(!buildToken.containsMatchIn(modMeta.displayName) && !buildToken.containsMatchIn(modMeta.version) &&
                    !buildToken.containsMatchIn(modMeta.modId) &&
                    (idValue !is StringLiteralExpr || !buildToken.containsMatchIn(idValue.asString()))
                ) { "Unresolved build token in @Mod identity or metadata cannot be packaged for Forge 1.12.2" }
                val escName = escapeJavaString(modMeta.displayName)
                val escVer = escapeJavaString(modMeta.version)
                addEdit(as_, ae, "@Mod(modid = ${modAnn.memberValue}, name = \"$escName\", version = \"$escVer\"$remoteAttr)")
            } else if (modAnn is NormalAnnotationExpr && clsDisplayTestStmts.isNotEmpty() &&
                modAnn.pairs.none { it.nameAsString == "acceptableRemoteVersions" }
            ) {
                val (_, ae) = bounds(modAnn)
                addEdit(ae - 1, ae - 1, remoteAttr)
            }
            for (dtStmt in clsDisplayTestStmts) {
                val (ds, de) = bounds(dtStmt)
                addEdit(ds, de, "")
            }
            if (clsDisplayTestStmts.isNotEmpty()) {
                removeImport("net.minecraftforge.fml.ModLoadingContext")
                removeImport("net.minecraftforge.fml.ExtensionPoint")
                removeImport("net.minecraftforge.fml.network.FMLNetworkConstants")
                if (isOwned("Pair", "org.apache.commons.lang3.tuple.Pair")) {
                    val hasOtherPairRef = unit.findAll(NameExpr::class.java).any {
                        it.nameAsString == "Pair" && !isInsideDisplayTestStmt(it)
                    } || unit.findAll(ClassOrInterfaceType::class.java).any {
                        it.nameAsString == "Pair" && !isInsideDisplayTestStmt(it)
                    }
                    if (!hasOtherPairRef) removeImport("org.apache.commons.lang3.tuple.Pair")
                }
            }

            // Restore forward-route @SidedProxy pattern:
            // ModporterClientProxyCreator + ModporterServerProxyCreator + `proxy = DistExecutor.unsafeRunForDist(...)`
            fun extractProxyCreatorImpl(holderName: String): Pair<ClassOrInterfaceDeclaration, String>? {
                val inner = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>()
                    .firstOrNull { it.nameAsString == holderName } ?: return null
                require(inner.isPrivate && inner.isStatic && inner.isFinal && inner.members.size == 1 &&
                    inner.extendedTypes.isEmpty() && inner.implementedTypes.isEmpty() && inner.annotations.isEmpty()
                ) { "Modified forward proxy creator '$holderName' cannot be removed safely" }
                val supMethod = inner.methods.singleOrNull { it.nameAsString == "supplier" && it.parameters.isEmpty() && it.isStatic } ?: return null
                val retStmt = supMethod.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
                val lam = retStmt.expression.orElse(null) as? LambdaExpr ?: return null
                val oce = unwrapLambdaExpr(lam) as? ObjectCreationExpr ?: return null
                if (lam.parameters.isNotEmpty() || oce.arguments.isNotEmpty() || oce.anonymousClassBody.isPresent ||
                    oce.scope.isPresent || '.' !in oce.type.nameWithScope
                ) return null
                return inner to oce.type.nameWithScope
            }
            val clientProxyCreator = extractProxyCreatorImpl("ModporterClientProxyCreator")
            val serverProxyCreator = extractProxyCreatorImpl("ModporterServerProxyCreator")
            var restoredSidedProxyField: String? = null
            if (clientProxyCreator != null && serverProxyCreator != null) {
                for (ctor in cls.constructors) {
                    for (stmt in ctor.body.statements) {
                        if (stmt !is ExpressionStmt) continue
                        val assign = stmt.expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
                        val targetName = (assign.target as? NameExpr)?.nameAsString ?: continue
                        val rhs = assign.value.toString().replace(Regex("\\s+"), " ")
                        if (rhs == "net.minecraftforge.fml.DistExecutor.unsafeRunForDist(() -> ModporterClientProxyCreator.supplier(), () -> ModporterServerProxyCreator.supplier())") {
                            val targetField = cls.fields.firstOrNull { f -> f.variables.any { it.nameAsString == targetName } }
                            if (targetField != null) {
                                require(restoredSidedProxyField == null && targetField.isStatic && !targetField.isFinal &&
                                    targetField.variables.singleOrNull()?.initializer?.isEmpty == true &&
                                    !isShadowedByLocalOrParam(assign, targetName) &&
                                    assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN &&
                                    targetField.annotations.none { it.nameAsString.endsWith("SidedProxy") }
                                ) { "Ambiguous or conflicting forward proxy assignment to '$targetName'" }
                                restoredSidedProxyField = targetName
                                val (ss, se) = bounds(stmt)
                                addEdit(ss, se, "")
                                val (cs, ce) = bounds(clientProxyCreator.first)
                                addEdit(cs, ce, "")
                                val (svs, sve) = bounds(serverProxyCreator.first)
                                addEdit(svs, sve, "")
                                val (fs, _) = bounds(targetField)
                                val escClient = escapeJavaString(clientProxyCreator.second)
                                val escServer = escapeJavaString(serverProxyCreator.second)
                                addEdit(fs, fs, "@net.minecraftforge.fml.common.SidedProxy(clientSide = \"$escClient\", serverSide = \"$escServer\")\n    ")
                            }
                        }
                    }
                }
            }
            if (restoredSidedProxyField == null && cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().any {
                    it.nameAsString in setOf("ModporterClientProxyCreator", "ModporterServerProxyCreator")
                }) {
                throw IllegalArgumentException("Incomplete forward-route Modporter proxy creator pattern in @Mod class '${cls.nameAsString}'")
            }

            // Detect setup listeners registered in @Mod constructor: `bus.addListener(this::setup)`
            // AND `MinecraftForge.EVENT_BUS.addListener([priority,] this::handler)`
            val promotedSetupMethods = mutableSetOf<String>()
            val promotedForgeBusMethods = linkedMapOf<String, String?>() // methodName -> optional EventPriority expr
            val hasMinecraftForgeImport = isOwned("MinecraftForge", "net.minecraftforge.common.MinecraftForge")
            for (ctor in cls.constructors) {
                val busVarNames = mutableSetOf<String>()
                var forgeRegisterEmitted = ctor.body.statements.any {
                    val t = it.toString()
                    ("MinecraftForge.EVENT_BUS.register(this)" in t)
                }
                for (stmt in ctor.body.statements) {
                    val sText = stmt.toString()
                    // `IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();`
                    if (stmt is ExpressionStmt && stmt.expression.isVariableDeclarationExpr) {
                        val vde = stmt.expression.asVariableDeclarationExpr()
                        val single = vde.variables.singleOrNull()
                        if (single != null && single.initializer.isPresent &&
                            "getModEventBus()" in single.initializer.get().toString()
                        ) {
                            busVarNames += single.nameAsString
                            val (ss, se) = bounds(stmt)
                            addEdit(ss, se, "")
                            continue
                        }
                    }
                    if (stmt is ExpressionStmt && stmt.expression is MethodCallExpr) {
                        val mc = stmt.expression as MethodCallExpr
                        val scopeStr = mc.scope.orElse(null)?.toString().orEmpty()
                        val isForgeBusCall = (hasMinecraftForgeImport && scopeStr == "MinecraftForge.EVENT_BUS") ||
                            scopeStr == "net.minecraftforge.common.MinecraftForge.EVENT_BUS"
                        if (isForgeBusCall && mc.nameAsString == "addListener" && mc.arguments.size in 1..2) {
                            val arg = mc.arguments.last()
                            val prioArg = if (mc.arguments.size == 2) mc.getArgument(0).toString() else null
                            val validPriority = prioArg == null || "EventPriority." in prioArg
                            if (validPriority && arg is MethodReferenceExpr && arg.scope.toString() == "this") {
                                promotedForgeBusMethods[arg.identifier] = prioArg
                                val (ss, se) = bounds(stmt)
                                val rep = if (!forgeRegisterEmitted) {
                                    forgeRegisterEmitted = true
                                    "MinecraftForge.EVENT_BUS.register(this);"
                                } else {
                                    ""
                                }
                                addEdit(ss, se, rep)
                                continue
                            } else {
                                throw IllegalArgumentException("Unsupported MinecraftForge.EVENT_BUS.addListener argument in @Mod constructor: $arg")
                            }
                        }
                        val isBusCall = scopeStr in busVarNames || "getModEventBus()" in scopeStr
                        if (isBusCall && mc.nameAsString == "addListener" && mc.arguments.size in 1..2) {
                            val arg = mc.arguments.last()
                            val validPriority = mc.arguments.size == 1 ||
                                "EventPriority." in mc.getArgument(0).toString()
                            if (validPriority && arg is MethodReferenceExpr) {
                                promotedSetupMethods += arg.identifier
                                val (ss, se) = bounds(stmt)
                                addEdit(ss, se, "")
                                continue
                            } else if (validPriority && arg is LambdaExpr && arg.parameters.size == 1) {
                                val pName = arg.parameters[0].nameAsString
                                val lamCall = unwrapLambdaExpr(arg) as? MethodCallExpr
                                val lamScope = lamCall?.scope?.orElse(null)?.toString()
                                val matchesOwnMethod = lamCall != null &&
                                    lamCall.arguments.size == 1 &&
                                    lamCall.getArgument(0).toString() == pName &&
                                    (lamScope == null || lamScope == "this" || lamScope == cls.nameAsString)
                                if (matchesOwnMethod) {
                                    promotedSetupMethods += lamCall!!.nameAsString
                                    val (ss, se) = bounds(stmt)
                                    addEdit(ss, se, "")
                                    continue
                                } else {
                                    throw IllegalArgumentException("Unsupported IEventBus.addListener argument in @Mod constructor: $arg")
                                }
                            } else {
                                throw IllegalArgumentException("Unsupported IEventBus.addListener argument in @Mod constructor: $arg")
                            }
                        }
                        // Remove `BLOCKS.register(modEventBus);` / `ITEMS.register(modEventBus);`
                        if (mc.nameAsString == "register" && mc.arguments.size == 1 &&
                            (mc.getArgument(0).toString() in busVarNames || "getModEventBus()" in mc.getArgument(0).toString())
                        ) {
                            val (ss, se) = bounds(stmt)
                            addEdit(ss, se, "")
                            continue
                        }
                    }
                    if ("getModEventBus()" in sText) {
                        throw IllegalArgumentException("Unsupported FMLJavaModLoadingContext.getModEventBus() usage in @Mod constructor: $sText")
                    }
                }
            }
            if (hasJavaFmlCtx) removeImport("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
            if (hasIEventBus) removeImport("net.minecraftforge.eventbus.api.IEventBus")

            // Promote Forge EVENT_BUS listener methods lowered from `MinecraftForge.EVENT_BUS.addListener(this::method)`
            for ((mName, prioExpr) in promotedForgeBusMethods) {
                val matching = cls.methods.filter { it.nameAsString == mName && it.parameters.size == 1 }
                val target = matching.singleOrNull()
                    ?: throw IllegalArgumentException("Cannot uniquely resolve Forge event listener method '$mName' on @Mod class '${cls.nameAsString}'")
                val pTypeStr = target.getParameter(0).typeAsString
                val rootSimple = pTypeStr.substringBefore('.')
                val resolvedParamFqn = if ('.' in pTypeStr && pTypeStr.startsWith("net.minecraftforge.")) {
                    pTypeStr
                } else if ('.' in pTypeStr) {
                    importsBySimple[rootSimple]?.let { "$it.${pTypeStr.substringAfter('.')}" } ?: pTypeStr
                } else {
                    importsBySimple[pTypeStr] ?: pTypeStr
                }
                val isForgeEvent = resolvedParamFqn.startsWith("net.minecraftforge.event.") ||
                    resolvedParamFqn.startsWith("net.minecraftforge.client.event.") ||
                    resolvedParamFqn.startsWith("net.minecraftforge.fml.common.gameevent.") ||
                    resolveImportRename(resolvedParamFqn)?.startsWith("net.minecraftforge.") == true
                require(isForgeEvent) {
                    "Method '$mName($pTypeStr)' registered via MinecraftForge.EVENT_BUS.addListener does not take a proven Forge Event parameter"
                }
                extraImports += "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"
                val subAnn = if (prioExpr != null) "@SubscribeEvent(priority = $prioExpr)" else "@SubscribeEvent"
                val visMod = target.modifiers.firstOrNull {
                    it.keyword == com.github.javaparser.ast.Modifier.Keyword.PRIVATE ||
                        it.keyword == com.github.javaparser.ast.Modifier.Keyword.PROTECTED
                }
                val hasPublic = target.modifiers.any { it.keyword == com.github.javaparser.ast.Modifier.Keyword.PUBLIC }
                val hasSub = target.annotations.any { it.nameAsString.endsWith("SubscribeEvent") }
                if (visMod != null) {
                    val (vs, ve) = bounds(visMod)
                    val prefix = if (!hasSub) "$subAnn\n    " else ""
                    addEdit(vs, ve, "${prefix}public")
                } else if (!hasPublic) {
                    val (ms, _) = bounds(target)
                    val prefix = if (!hasSub) "$subAnn\n    " else ""
                    addEdit(ms, ms, "${prefix}public ")
                } else if (!hasSub) {
                    val (ms, _) = bounds(target)
                    addEdit(ms, ms, "$subAnn\n    ")
                }
            }

            // Promote setup & server lifecycle methods on @Mod class to @Mod.EventHandler
            for (m in cls.methods) {
                val p0 = m.parameters.singleOrNull() ?: continue
                val pt = p0.typeAsString
                val isCommonSetup = (hasCommonSetupImport && pt == "FMLCommonSetupEvent") ||
                    pt == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent"
                val isClientSetup = (hasClientSetupImport && pt == "FMLClientSetupEvent") ||
                    pt == "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"
                val isServerLifecycle = pt in serverLifecycleSimpleNames &&
                    (ownedFqn(pt)?.startsWith("net.minecraftforge.fml.event.server.") == true)

                if (isCommonSetup || isClientSetup) {
                    require(m.nameAsString in promotedSetupMethods) {
                        "Unwired lifecycle setup method '${m.nameAsString}($pt)' in @Mod class '${cls.nameAsString}'"
                    }
                    val bodyNode = m.body.orElse(null)
                    val inner = forwardLifecycleWrappers[m]
                    val event = p0.nameAsString
                    val targetEventSimple = if (inner != null) {
                        extractForwardLifecycleEventSimple(requireNotNull(bodyNode))
                    } else {
                        require(bodyNode?.findAll(MethodCallExpr::class.java)?.none { it.nameAsString == "enqueueWork" } != false) {
                            "FML setup method uses event.enqueueWork(...) which has no direct Forge 1.12.2 equivalent"
                        }
                        "FMLInitializationEvent"
                    }
                    if (bodyNode != null && (inner != null || (isClientSetup && bodyNode.statements.isNotEmpty()))) {
                        // Keep the original user span, including literals and comments.
                        // Normal AST visitors can still edit expressions inside it.
                        val (bs, be) = bounds(bodyNode)
                        val (us, ue) = bounds(inner ?: bodyNode)
                        val guard = if (isClientSetup) " if ($event.getSide().isClient()) {" else ""
                        addEdit(bs, us + 1, "{$guard")
                        addEdit(ue - 1, be, if (isClientSetup) "} }" else "}")
                    }
                    val (ts, te) = bounds(p0.type)
                    addEdit(ts, te, targetEventSimple)
                    extraImports += "net.minecraftforge.fml.common.event.$targetEventSimple"
                    if (isCommonSetup) removeImport("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent")
                    if (isClientSetup) removeImport("net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent")
                    val existingSub = m.annotations.firstOrNull { it.nameAsString.endsWith("SubscribeEvent") }
                    if (existingSub != null) {
                        val (as_, ae) = bounds(existingSub)
                        addEdit(as_, ae, "@Mod.EventHandler")
                    } else {
                        val (ms, _) = bounds(m)
                        addEdit(ms, ms, "@Mod.EventHandler\n    ")
                    }
                } else if (isServerLifecycle) {
                    val existingSub = m.annotations.firstOrNull { it.nameAsString.endsWith("SubscribeEvent") }
                    if (existingSub != null) {
                        val (as_, ae) = bounds(existingSub)
                        addEdit(as_, ae, "@Mod.EventHandler")
                    }
                } else if (generatedMember(pt, "ModporterLegacyLoader", "FMLConstructionEvent")) {
                    val hasHandler = m.annotations.any { it.nameAsString.endsWith("EventHandler") }
                    if (!hasHandler) {
                        val (ms, _) = bounds(m)
                        addEdit(ms, ms, "@Mod.EventHandler\n    ")
                    }
                }
            }
        }

        // 4. DeferredRegister<Block|Item|Effect|SoundEvent> lowering inside declaring classes
        val localDeferred = collectDeferredRegistrations(unit, modMeta)
        if (localDeferred.isNotEmpty()) {
            removeImport("net.minecraftforge.registries.DeferredRegister")
            removeImport("net.minecraftforge.fml.RegistryObject")
            removeImport("net.minecraftforge.registries.RegistryObject")
            val hasExternalForgeRegistriesRef = unit.findAll(FieldAccessExpr::class.java).any { fa ->
                !isInsideRemovedDeferredField(fa, localDeferred) && fa.scope.toString() == "ForgeRegistries"
            }
            if (!hasExternalForgeRegistriesRef) {
                removeImport("net.minecraftforge.registries.ForgeRegistries")
            }
            extraImports += "net.minecraftforge.event.RegistryEvent"
            extraImports += "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"

            val byClass = localDeferred.groupBy { it.ownerClass }
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val infos = byClass[cls.nameAsString] ?: continue
                val infoByField = infos.associateBy { it.fieldName }
                // Remove DeferredRegister fields and convert RegistryObject<T> fields -> plain static fields
                for (field in cls.fields) {
                    val v = field.variables.singleOrNull() ?: continue
                    val tStr = v.typeAsString
                    if (tStr.startsWith("DeferredRegister<") || tStr.startsWith("net.minecraftforge.registries.DeferredRegister<")) {
                        val (fs, fe) = bounds(field)
                        addEdit(fs, fe, "")
                    } else if (v.nameAsString in infoByField) {
                        val info = infoByField.getValue(v.nameAsString)
                        val (fs, fe) = bounds(field)
                        val targetValType = renameSimpleTypeIfOwned(info.valueType, importsBySimple)
                        addEdit(fs, fe, "public static $targetValType ${info.fieldName};")
                    }
                }
                // Generate @Mod.EventBusSubscriber inner registration class (clean static Forge 1.12.2 registration)
                val modIdExpr = infos.first().modIdExpr
                val blockInfos = infos.filter { it.registryKind == "BLOCK" }
                val itemInfos = infos.filter { it.registryKind == "ITEM" }
                val potionInfos = infos.filter { it.registryKind == "POTION" }
                val soundInfos = infos.filter { it.registryKind == "SOUND_EVENT" }
                val genBlock = buildString {
                    append("\n\n    @net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = $modIdExpr)\n")
                    append("    public static final class ModPorterRegistryBridge {\n")
                    if (blockInfos.isNotEmpty()) {
                        extraImports += "net.minecraft.block.Block"
                        append("        @SubscribeEvent\n")
                        append("        public static void onRegisterBlocks(RegistryEvent.Register<Block> event) {\n")
                        for (b in blockInfos) {
                            val loweredExpr = lowerBlockOrItemCreationText(b.supplierExpr, importsBySimple, extraImports)
                            val targetType = renameSimpleTypeIfOwned(b.valueType, importsBySimple)
                            append("            ${cls.nameAsString}.${b.fieldName} = ($targetType) ($loweredExpr).setRegistryName(${b.modIdExpr}, \"${b.regName}\").setTranslationKey(${b.modIdExpr} + \".${b.regName}\");\n")
                            append("            event.getRegistry().register(${cls.nameAsString}.${b.fieldName});\n")
                        }
                        append("        }\n")
                    }
                    if (itemInfos.isNotEmpty()) {
                        extraImports += "net.minecraft.item.Item"
                        append("        @SubscribeEvent\n")
                        append("        public static void onRegisterItems(RegistryEvent.Register<Item> event) {\n")
                        for (it in itemInfos) {
                            val loweredExpr = lowerBlockOrItemCreationText(it.supplierExpr, importsBySimple, extraImports)
                            val targetType = renameSimpleTypeIfOwned(it.valueType, importsBySimple)
                            append("            ${cls.nameAsString}.${it.fieldName} = ($targetType) ($loweredExpr).setRegistryName(${it.modIdExpr}, \"${it.regName}\").setTranslationKey(${it.modIdExpr} + \".${it.regName}\");\n")
                            append("            event.getRegistry().register(${cls.nameAsString}.${it.fieldName});\n")
                        }
                        append("        }\n")
                    }
                    if (potionInfos.isNotEmpty()) {
                        extraImports += "net.minecraft.potion.Potion"
                        append("        @SubscribeEvent\n")
                        append("        public static void onRegisterPotions(RegistryEvent.Register<Potion> event) {\n")
                        for (p in potionInfos) {
                            val targetType = renameSimpleTypeIfOwned(p.valueType, importsBySimple)
                            append("            ${cls.nameAsString}.${p.fieldName} = ($targetType) (${p.supplierExpr}).setRegistryName(${p.modIdExpr}, \"${p.regName}\").setPotionName(\"effect.\" + ${p.modIdExpr} + \".${p.regName}\");\n")
                            append("            event.getRegistry().register(${cls.nameAsString}.${p.fieldName});\n")
                        }
                        append("        }\n")
                    }
                    if (soundInfos.isNotEmpty()) {
                        extraImports += "net.minecraft.util.SoundEvent"
                        append("        @SubscribeEvent\n")
                        append("        public static void onRegisterSoundEvents(RegistryEvent.Register<SoundEvent> event) {\n")
                        for (s in soundInfos) {
                            val targetType = renameSimpleTypeIfOwned(s.valueType, importsBySimple)
                            append("            ${cls.nameAsString}.${s.fieldName} = ($targetType) (${s.supplierExpr}).setRegistryName(${s.modIdExpr}, \"${s.regName}\");\n")
                            append("            event.getRegistry().register(${cls.nameAsString}.${s.fieldName});\n")
                        }
                        append("        }\n")
                    }
                    append("    }\n")
                }
                val clsEnd = bounds(cls).second - 1 // right before closing '}'
                addEdit(clsEnd, clsEnd, genBlock)
            }
        }

        // Unwrap `REGISTRY_OBJECT.get()` -> `REGISTRY_OBJECT` strictly within proven owner/import scope (never globally)
        if (globalRegistryObjects.isNotEmpty()) {
            val unitPkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            val staticFieldOwners = linkedMapOf<String, String>()
            val staticWildcardOwners = linkedSetOf<String>()
            for (imp in unit.imports) {
                if (!imp.isStatic) continue
                val fqn = imp.nameAsString
                if (imp.isAsterisk) {
                    staticWildcardOwners += fqn
                } else {
                    val lastDot = fqn.lastIndexOf('.')
                    if (lastDot > 0) {
                        staticFieldOwners[fqn.substring(lastDot + 1)] = fqn.substring(0, lastDot)
                    }
                }
            }
            for (mc in unit.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "get" || mc.arguments.isNotEmpty()) continue
                if (isInsideRemovedDeferredField(mc, localDeferred)) continue
                val scope = mc.scope.orElse(null) ?: continue
                val matches = when (scope) {
                    is NameExpr -> {
                        val fname = scope.nameAsString
                        if (isShadowedByLocalOrParam(mc, fname)) {
                            false
                        } else {
                            val enclosingCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            val enclosingFqn = enclosingCls?.let {
                                if (unitPkg.isEmpty()) it.nameAsString else "$unitPkg.${it.nameAsString}"
                            }
                            (enclosingFqn != null && (enclosingFqn to fname) in globalRegistryObjects) ||
                                (staticFieldOwners[fname]?.let { (it to fname) in globalRegistryObjects } == true) ||
                                staticWildcardOwners.any { (it to fname) in globalRegistryObjects }
                        }
                    }
                    is FieldAccessExpr -> {
                        val fname = scope.nameAsString
                        val ownerExpr = scope.scope.toString()
                        val resolvedOwner = if ('.' in ownerExpr) {
                            ownerExpr
                        } else {
                            importsBySimple[ownerExpr] ?: if (unitPkg.isEmpty()) ownerExpr else "$unitPkg.$ownerExpr"
                        }
                        (resolvedOwner to fname) in globalRegistryObjects
                    }
                    else -> false
                }
                if (matches) {
                    val (cs, ce) = bounds(mc)
                    addEdit(cs, ce, scope.toString())
                }
            }
        }

        // 5. @Mod.EventBusSubscriber & @OnlyIn annotations
        for (ann in unit.findAll(AnnotationExpr::class.java)) {
            val an = ann.nameAsString
            if (an == "Mod.EventBusSubscriber" || an == "net.minecraftforge.fml.common.Mod.EventBusSubscriber" ||
                an == "EventBusSubscriber"
            ) {
                if (ann is NormalAnnotationExpr) {
                    if (ann.pairs.any { it.nameAsString == "bus" }) {
                        removeImport("net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus")
                    }
                    val kept = ann.pairs.filter { it.nameAsString != "bus" }
                        .map { p ->
                            val v = p.value.toString()
                                .replace("Dist.CLIENT", "Side.CLIENT")
                                .replace("Dist.DEDICATED_SERVER", "Side.SERVER")
                            "${p.nameAsString} = $v"
                        }
                    val (as_, ae) = bounds(ann)
                    if (kept.isEmpty()) {
                        addEdit(as_, ae, "@$an")
                    } else {
                        addEdit(as_, ae, "@$an(${kept.joinToString(", ")})")
                    }
                } else if (ann is SingleMemberAnnotationExpr) {
                    val v = ann.memberValue.toString()
                        .replace("Dist.CLIENT", "Side.CLIENT")
                        .replace("Dist.DEDICATED_SERVER", "Side.SERVER")
                    if (v != ann.memberValue.toString()) {
                        val (as_, ae) = bounds(ann)
                        addEdit(as_, ae, "@$an($v)")
                    }
                }
            } else if ((an == "OnlyIn" && isOwned("OnlyIn", "net.minecraftforge.api.distmarker.OnlyIn")) ||
                an == "net.minecraftforge.api.distmarker.OnlyIn"
            ) {
                val (as_, ae) = bounds(ann)
                val replaced = ann.toString()
                    .replaceFirst("@net.minecraftforge.api.distmarker.OnlyIn", "@net.minecraftforge.fml.relauncher.SideOnly")
                    .replaceFirst("@OnlyIn", "@SideOnly")
                    .replace("net.minecraftforge.api.distmarker.Dist.CLIENT", "net.minecraftforge.fml.relauncher.Side.CLIENT")
                    .replace("net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER", "net.minecraftforge.fml.relauncher.Side.SERVER")
                    .replace("Dist.CLIENT", "Side.CLIENT")
                    .replace("Dist.DEDICATED_SERVER", "Side.SERVER")
                addEdit(as_, ae, replaced)
            }
        }

        // 6. Block & Item `Properties` in `super(...)` constructor calls (inside Block/Item subclasses)
        val hasAbsBlockProps = isOwned("AbstractBlock", "net.minecraft.block.AbstractBlock") ||
            "net.minecraft.block.AbstractBlock" in source
        val hasBlockImport = isOwned("Block", "net.minecraft.block.Block")
        val hasItemImport = isOwned("Item", "net.minecraft.item.Item")
        val hasBlockItemImport = isOwned("BlockItem", "net.minecraft.item.BlockItem")
        val hasEffectImport = isOwned("Effect", "net.minecraft.potion.Effect")
        val hasEffectTypeImport = isOwned("EffectType", "net.minecraft.potion.EffectType")
        val hasItemGroupImport = isOwned("ItemGroup", "net.minecraft.item.ItemGroup")
        val itemGroupSubclasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.extendedTypes.any { ext ->
                ext.nameWithScope == "net.minecraft.item.ItemGroup" ||
                    ext.nameWithScope == "net.minecraft.creativetab.CreativeTabs" ||
                    (hasItemGroupImport && ext.nameAsString == "ItemGroup")
            }
        }.toSet()
        for (cls in itemGroupSubclasses) {
            for (m in cls.methods) {
                if (m.nameAsString == "makeIcon" && m.parameters.isEmpty()) {
                    val (ns, ne) = bounds(m.name)
                    addEdit(ns, ne, "createIcon")
                } else if (m.nameAsString == "fillItemList" && m.parameters.size == 1) {
                    val (ns, ne) = bounds(m.name)
                    addEdit(ns, ne, "displayAllRelevantItems")
                    for (mc in m.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString == "fillItemList" && mc.arguments.size == 1 &&
                            mc.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                        ) {
                            val (cns, cne) = bounds(mc.name)
                            addEdit(cns, cne, "displayAllRelevantItems")
                        }
                    }
                }
            }
        }
        val effectSubclasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.extendedTypes.any { ext ->
                ext.nameWithScope == "net.minecraft.potion.Effect" || (hasEffectImport && ext.nameAsString == "Effect")
            }
        }.toSet()
        for (cls in effectSubclasses) {
            for (m in cls.methods) {
                if (m.nameAsString == "applyEffectTick" && m.parameters.size == 2) {
                    val (ns, ne) = bounds(m.name)
                    addEdit(ns, ne, "performEffect")
                } else if (m.nameAsString == "isDurationEffectTick" && m.parameters.size == 2) {
                    val (ns, ne) = bounds(m.name)
                    addEdit(ns, ne, "isReady")
                }
            }
        }
        val loweredEffectTypeExprs = identityNodeSet()
        for (eci in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (eci.isThis || eci.arguments.isEmpty()) continue
            val enclCls = eci.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (enclCls in effectSubclasses && eci.arguments.size == 2) {
                val arg0 = eci.getArgument(0)
                val t0 = arg0.toString()
                if ((hasEffectTypeImport && t0.startsWith("EffectType.")) || t0.startsWith("net.minecraft.potion.EffectType.")) {
                    val kind = t0.substringAfterLast('.')
                    require(kind in setOf("HARMFUL", "BENEFICIAL", "NEUTRAL")) {
                        "Unsupported 1.16.5 EffectType constant '$t0' in Effect super(...) call"
                    }
                    val isBad = kind == "HARMFUL"
                    val (es, ee) = bounds(eci)
                    val colorArg = eci.getArgument(1)
                    val extra = if (kind == "BENEFICIAL") "\n        this.setBeneficial();" else ""
                    addEdit(es, ee, "super($isBad, $colorArg);$extra")
                    loweredEffectTypeExprs += arg0
                    removeImport("net.minecraft.potion.EffectType")
                    continue
                } else {
                    throw IllegalArgumentException(
                        "1.16.5 Effect constructor super($t0, ...) requires a proven EffectType constant (HARMFUL/BENEFICIAL/NEUTRAL) for Forge 1.12.2 Potion"
                    )
                }
            }
            val lastArg = eci.arguments.last()
            val lastText = lastArg.toString()
            if (eci.arguments.size == 1 && isBlockPropertiesCreationText(lastText) &&
                (hasAbsBlockProps || hasBlockImport)
            ) {
                val (mat, setters) = parseBlockPropertiesChain(lastArg)
                val (es, ee) = bounds(eci)
                val stmtLines = buildString {
                    append("super($mat);")
                    for (s in setters) append("\n        this.$s;")
                }
                addEdit(es, ee, stmtLines)
            } else if (eci.arguments.size == 1 &&
                (lastText.startsWith("new net.minecraft.item.Item.Properties()") ||
                    (lastText.startsWith("new Item.Properties()") && hasItemImport))
            ) {
                val setters = parseItemPropertiesChain(lastArg)
                val (es, ee) = bounds(eci)
                val stmtLines = buildString {
                    append("super();")
                    for (s in setters) append("\n        this.$s;")
                }
                addEdit(es, ee, stmtLines)
            } else if (eci.arguments.size == 2 &&
                (lastText.startsWith("new net.minecraft.item.Item.Properties()") ||
                    (lastText.startsWith("new Item.Properties()") && (hasItemImport || hasBlockItemImport)))
            ) {
                val setters = parseItemPropertiesChain(lastArg)
                val (es, ee) = bounds(eci)
                val blockArg = eci.getArgument(0)
                val stmtLines = buildString {
                    append("super($blockArg);")
                    for (s in setters) append("\n        this.$s;")
                }
                addEdit(es, ee, stmtLines)
            }
        }

        // Fail closed on any unlowered EffectType type/field reference so EffectType never leaks to javac
        val effectTypeInScope = hasEffectTypeImport || "net.minecraft.potion" in wildcardPackages
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            val full = cit.nameWithScope
            if (full == "net.minecraft.potion.EffectType" || (effectTypeInScope && full == "EffectType")) {
                throw IllegalArgumentException(
                    "Unlowered 1.16.5 EffectType reference '$full' has no Forge 1.12.2 equivalent"
                )
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in loweredEffectTypeExprs) continue
            val sc = fa.scope.toString()
            if (sc == "net.minecraft.potion.EffectType" || (effectTypeInScope && sc == "EffectType")) {
                throw IllegalArgumentException(
                    "Unlowered 1.16.5 EffectType expression '$fa' has no Forge 1.12.2 equivalent"
                )
            }
        }
        if (hasEffectTypeImport && loweredEffectTypeExprs.isEmpty()) {
            removeImport("net.minecraft.potion.EffectType")
        }

        // Direct `new Block(Properties.create(...))` / `new Item(new Item.Properties()...)` / `new BlockItem(b, new Item.Properties()...)`
        // outside already-removed DeferredRegister field initializers
        val hasItemParticleDataImport = isOwned("ItemParticleData", "net.minecraft.particles.ItemParticleData")
        val hasParticleTypesImport = isOwned("ParticleTypes", "net.minecraft.particles.ParticleTypes")
        val loweredItemParticleNodes = identityNodeSet()
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (isInsideRemovedDeferredField(oce, localDeferred)) continue
            val tn = oce.type.nameAsString
            val tFull = oce.type.nameWithScope
            val isOwnedItemParticle = tFull == "net.minecraft.particles.ItemParticleData" ||
                ((hasItemParticleDataImport || "net.minecraft.particles" in wildcardPackages) && tn == "ItemParticleData")
            if (tn == "Block" && hasBlockImport && oce.arguments.size == 1) {
                val argText = oce.getArgument(0).toString()
                if (isBlockPropertiesCreationText(argText)) {
                    val (os, oe) = bounds(oce)
                    addEdit(os, oe, lowerBlockOrItemCreationText(oce.toString(), importsBySimple, extraImports))
                }
            } else if (tn == "Item" && hasItemImport && oce.arguments.size == 1 && oce.getArgument(0).toString().startsWith("new Item.Properties()")) {
                val (os, oe) = bounds(oce)
                addEdit(os, oe, lowerBlockOrItemCreationText(oce.toString(), importsBySimple, extraImports))
            } else if (tn == "BlockItem" && hasBlockItemImport && oce.arguments.size == 2 && oce.getArgument(1).toString().startsWith("new Item.Properties()")) {
                val (os, oe) = bounds(oce)
                addEdit(os, oe, lowerBlockOrItemCreationText(oce.toString(), importsBySimple, extraImports))
            } else if (isOwnedItemParticle) {
                val arg0Str = oce.arguments.firstOrNull()?.toString().orEmpty()
                val validParticleType = oce.arguments.size == 2 && (
                    arg0Str == "net.minecraft.particles.ParticleTypes.ITEM" ||
                        ((hasParticleTypesImport || "net.minecraft.particles" in wildcardPackages) && arg0Str == "ParticleTypes.ITEM")
                    )
                val parentCall = oce.parentNode.orElse(null) as? MethodCallExpr
                val isSupportedParticleCall = validParticleType &&
                    parentCall != null &&
                    parentCall.nameAsString in setOf("spawnParticle", "addParticle") &&
                    parentCall.arguments.firstOrNull() === oce
                if (!isSupportedParticleCall) {
                    throw IllegalArgumentException(
                        "1.16.5 ItemParticleData outside supported spawnParticle/addParticle call cannot be lowered losslessly to Forge 1.12.2 EnumParticleTypes.ITEM_CRACK"
                    )
                }
                val call = parentCall!!
                if (call.arguments.size >= 8) {
                    // Trailing int... item ID & metadata args are already present
                    if (call.nameAsString == "addParticle") {
                        val (ns, ne) = bounds(call.name)
                        addEdit(ns, ne, "spawnParticle")
                    }
                    val (os, oe) = bounds(oce)
                    addEdit(os, oe, "EnumParticleTypes.ITEM_CRACK")
                } else if (call.arguments.size == 7) {
                    // Native 1.16.5 7-arg addParticle/spawnParticle: preserve stack item ID & metadata without double-evaluating side effects
                    val stackExpr = oce.getArgument(1)
                    if (!isSideEffectFreeExpr(stackExpr)) {
                        throw IllegalArgumentException(
                            "1.16.5 ItemParticleData with non-simple ItemStack expression '$stackExpr' requires manual extraction before Forge 1.12.2 EnumParticleTypes.ITEM_CRACK lowering"
                        )
                    }
                    if (call.nameAsString == "addParticle") {
                        val (ns, ne) = bounds(call.name)
                        addEdit(ns, ne, "spawnParticle")
                    }
                    val (os, oe) = bounds(oce)
                    addEdit(os, oe, "EnumParticleTypes.ITEM_CRACK")
                    val (_, lastArgEnd) = bounds(call.arguments.last())
                    addEdit(
                        lastArgEnd,
                        lastArgEnd,
                        ", net.minecraft.item.Item.getIdFromItem($stackExpr.getItem()), $stackExpr.getItemDamage()",
                    )
                } else {
                    throw IllegalArgumentException(
                        "1.16.5 ${call.nameAsString} with ItemParticleData and ${call.arguments.size} arguments has no verified Forge 1.12.2 lowering"
                    )
                }
                loweredItemParticleNodes += oce.type
                extraImports += "net.minecraft.util.EnumParticleTypes"
                removeImport("net.minecraft.particles.ItemParticleData")
                removeImport("net.minecraft.particles.ParticleTypes")
            }
        }
        // Fail closed on any residual unlowered ItemParticleData type reference
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in loweredItemParticleNodes) continue
            val full = cit.nameWithScope
            if (full == "net.minecraft.particles.ItemParticleData" ||
                ((hasItemParticleDataImport || "net.minecraft.particles" in wildcardPackages) && full == "ItemParticleData")
            ) {
                throw IllegalArgumentException(
                    "Unlowered 1.16.5 ItemParticleData reference '$full' has no Forge 1.12.2 equivalent"
                )
            }
        }

        // 7. Owned CompoundNBT / LivingEntity / Entity / ItemStack / Minecraft / ShaderGroup / Framebuffer method rewrites
        val resolvedTypes = java.util.IdentityHashMap<NameExpr, String>()
        fun receiverType(use: NameExpr): String = resolvedTypes.getOrPut(use) {
            val raw = resolveVarTypeInEnclosingScope(use, use.nameAsString) ?: return@getOrPut ""
            val root = raw.substringBefore('.')
            val imported = importsBySimple[root] ?: return@getOrPut raw
            if (root in declaredClassNames) return@getOrPut ""
            imported + raw.removePrefix(root)
        }
        val livingTypes = livingOwnedTypes.map { it.second }.toSet()
        val entityTypes = entityOwnedTypes.map { it.second }.toSet()
        val worldTypes = worldOwnedTypes.map { it.second }.toSet()
        val textComponentTypes = textComponentOwnedTypes.map { it.second }.toSet()
        val initGuiEventTypes = initGuiEventOwnedTypes.map { (simple, owner) ->
            owner + simple.removePrefix(simple.substringBefore('.'))
        }.toSet()
        val overlayType = "net.minecraftforge.client.event.RenderGameOverlayEvent"
        val overlayTypes = setOf("", ".Pre", ".Post", ".Text", ".Chat", ".BossInfo").map { overlayType + it }.toSet()
        fun isOverlayReceiver(expr: NameExpr): Boolean = receiverType(expr) in overlayTypes
        val hasAbstractGuiImport = isOwned("AbstractGui", "net.minecraft.client.gui.AbstractGui")
        val hasBiomesImport = isOwned("Biomes", "net.minecraft.world.biome.Biomes")
        val hasHorizontalBlockImport = isOwned("HorizontalBlock", "net.minecraft.block.HorizontalBlock")
        val hasGoalImport = isOwned("Goal", "net.minecraft.entity.ai.goal.Goal")
        val hasScreenImport = isOwned("Screen", "net.minecraft.client.gui.screen.Screen")
        val hasStringTextImport = isOwned("StringTextComponent", "net.minecraft.util.text.StringTextComponent")
        val hasRotatedPillarImport = isOwned("RotatedPillarBlock", "net.minecraft.block.RotatedPillarBlock")
        val hasLootParamsImport = isOwned("LootParameters", "net.minecraft.loot.LootParameters")
        val lootBuilderType = "net.minecraft.loot.LootContext.Builder"
        fun isLootBuilder(expr: Expression?): Boolean = when (expr) {
            is NameExpr -> receiverType(expr) == lootBuilderType
            is ObjectCreationExpr -> expr.type.nameWithScope == lootBuilderType ||
                (expr.type.nameWithScope == "LootContext.Builder" && isOwned("LootContext", "net.minecraft.loot.LootContext"))
            is MethodCallExpr -> expr.nameAsString in setOf("withLuck", "withNullableParameter") && isLootBuilder(expr.scope.orElse(null))
            else -> false
        }
        val loweredLootParamNodes = identityNodeSet()
        val loweredLogAxisNodes = identityNodeSet()
        val hasWorldImport = isOwned("World", "net.minecraft.world.World")
        val hasStyleImport = isOwned("Style", "net.minecraft.util.text.Style")
        val hasMatrixStackImport = isOwned("MatrixStack", "com.mojang.blaze3d.matrix.MatrixStack")
        val loweredMatrixStackNodes = identityNodeSet()
        val hasRenderSystemImport = isOwned("RenderSystem", "com.mojang.blaze3d.systems.RenderSystem")
        val hasMinecraftImport = isOwned("Minecraft", "net.minecraft.client.Minecraft")
        // Verify every RenderSystem reference is an explicitly verified 1-to-1 GlStateManager fog call; fail closed otherwise
        if (hasRenderSystemImport || "com.mojang.blaze3d.systems.RenderSystem" in source) {
            val allowedRenderSystemScopes = identityNodeSet()
            for (mc in unit.findAll(MethodCallExpr::class.java)) {
                val sc = mc.scope.orElse(null) ?: continue
                val scStr = sc.toString()
                val isRs = (hasRenderSystemImport && scStr == "RenderSystem") ||
                    scStr == "com.mojang.blaze3d.systems.RenderSystem"
                if (!isRs) continue
                val mapped = renderSystemAllowedMethods[mc.nameAsString]
                if (mapped == null || mc.arguments.size != mapped.second) {
                    throw IllegalArgumentException(
                        "1.15+ Blaze3D RenderSystem.${mc.nameAsString}(...) has no verified automatic Forge 1.12.2 GlStateManager backport"
                    )
                }
                allowedRenderSystemScopes += sc
                val (ss, se) = bounds(sc)
                addEdit(ss, se, "GlStateManager")
                if (mapped.first != mc.nameAsString) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, mapped.first)
                }
                extraImports += "net.minecraft.client.renderer.GlStateManager"
            }
            if (hasRenderSystemImport) {
                removeImport("com.mojang.blaze3d.systems.RenderSystem")
                val badRsName = unit.findAll(NameExpr::class.java).any { ne ->
                    ne.nameAsString == "RenderSystem" && ne !in allowedRenderSystemScopes
                }
                val badRsType = unit.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == "RenderSystem" || it.nameWithScope == "com.mojang.blaze3d.systems.RenderSystem"
                }
                if (badRsName || badRsType) {
                    throw IllegalArgumentException("Unsupported Blaze3D RenderSystem reference has no verified Forge 1.12.2 GlStateManager backport")
                }
            }
            val badRsFqn = unit.findAll(FieldAccessExpr::class.java).any { fa ->
                fa.toString() == "com.mojang.blaze3d.systems.RenderSystem" && fa !in allowedRenderSystemScopes
            }
            if (badRsFqn) {
                throw IllegalArgumentException("Unsupported Blaze3D RenderSystem reference has no verified Forge 1.12.2 GlStateManager backport")
            }
        }
        fun isMinecraftScopeExpr(expr: Expression?): Boolean {
            if (expr == null) return false
            if (expr is NameExpr && receiverType(expr) == "net.minecraft.client.Minecraft") return true
            if (expr is MethodCallExpr && expr.nameAsString == "getInstance" && expr.arguments.isEmpty()) {
                val s = expr.scope.map { it.toString() }.orElse("")
                return (hasMinecraftImport && s == "Minecraft") || s == "net.minecraft.client.Minecraft"
            }
            return false
        }
        fun unwrapEnclosed(expr: Expression?): Expression? {
            var cur = expr
            while (true) {
                val enc = cur as? com.github.javaparser.ast.expr.EnclosedExpr ?: return cur
                cur = enc.inner
            }
        }
        fun isOwnedEntityEventVar(node: Node, varName: String): Boolean {
            val t = resolveVarTypeInEnclosingScope(node, varName) ?: return false
            val root = t.substringBefore('.')
            val fqn = if ('.' in t && t.startsWith("net.minecraftforge.")) t
            else importsBySimple[root]?.let { if ('.' in t) "$it.${t.substringAfter('.')}" else it } ?: t
            return fqn.startsWith("net.minecraftforge.event.entity.")
        }
        fun isOwnedEntityScopeExpr(expr: Expression?): Boolean {
            val u = unwrapEnclosed(expr) ?: return false
            if (u is NameExpr && receiverType(u) in entityTypes) return true
            if (u is MethodCallExpr && u.nameAsString == "getRenderViewEntity" && u.arguments.isEmpty() &&
                isMinecraftScopeExpr(u.scope.orElse(null))
            ) return true
            if (u is MethodCallExpr && u.nameAsString in setOf("getEntity", "getEntityLiving") && u.arguments.isEmpty()) {
                val sc = u.scope.orElse(null)
                if (sc is NameExpr && isOwnedEntityEventVar(u, sc.nameAsString)) return true
            }
            if (u is com.github.javaparser.ast.expr.CastExpr) {
                val t = u.typeAsString
                return entityOwnedTypes.any { (s, f) -> t == f || (t == s && isOwned(s, f)) }
            }
            return false
        }
        fun isOwnedStyleExpr(expr: Expression?): Boolean {
            val u = unwrapEnclosed(expr) ?: return false
            if (u is NameExpr && receiverType(u) == "net.minecraft.util.text.Style") return true
            if (u is FieldAccessExpr && u.nameAsString == "EMPTY") {
                val sc = u.scope.toString()
                return (hasStyleImport && sc == "Style") || sc == "net.minecraft.util.text.Style"
            }
            if (u is ObjectCreationExpr) {
                val tFull = u.type.nameWithScope
                val tSimple = u.type.nameAsString
                return tFull == "net.minecraft.util.text.Style" || (hasStyleImport && tSimple == "Style")
            }
            if (u is MethodCallExpr && u.nameAsString == "getStyle" && u.arguments.isEmpty()) {
                val sc = u.scope.orElse(null)
                if (sc is NameExpr && receiverType(sc) in textComponentTypes) return true
            }
            if (u is MethodCallExpr && u.nameAsString in setOf("setFormatting", "applyFormat", "withColor", "setColor", "setBold", "setItalic", "setUnderlined", "setStrikethrough", "setObfuscated")) {
                return isOwnedStyleExpr(u.scope.orElse(null))
            }
            return false
        }
        fun isSingleArgStringTextCtor(expr: Expression): ObjectCreationExpr? {
            if (expr !is ObjectCreationExpr || expr.arguments.size != 1) return null
            val tFull = expr.type.nameWithScope
            val tSimple = expr.type.nameAsString
            return if (tFull == "net.minecraft.util.text.StringTextComponent" ||
                tFull == "net.minecraft.util.text.TextComponentString" ||
                (hasStringTextImport && tSimple == "StringTextComponent")
            ) expr else null
        }
        // Owned Item subclasses: `addInformation(ItemStack, World, List<ITextComponent>, ITooltipFlag)` -> `List<String>` + unwrap `tooltip.add(new StringTextComponent(x))`
        val itemSubclasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.extendedTypes.any { ext ->
                val n = ext.nameWithScope
                n == "net.minecraft.item.Item" || (hasItemImport && n == "Item") ||
                    n == "net.minecraft.item.BlockItem" || (hasBlockItemImport && n == "BlockItem")
            }
        }.toSet()
        val itemAddInfoTooltipParamByMethod = linkedMapOf<MethodDeclaration, String>()
        for (cls in itemSubclasses) {
            for (m in cls.methods) {
                if (m.nameAsString != "addInformation" || m.parameters.size != 4 || m.typeAsString != "void") continue
                fun matchesType(actual: String, fqn: String): Boolean =
                    actual == fqn || (actual == fqn.substringAfterLast('.') && isOwned(actual, fqn))
                if (!matchesType(m.getParameter(0).typeAsString, "net.minecraft.item.ItemStack") ||
                    !matchesType(m.getParameter(1).typeAsString, "net.minecraft.world.World") ||
                    !matchesType(m.getParameter(3).typeAsString, "net.minecraft.client.util.ITooltipFlag")
                ) continue
                val p2 = m.getParameter(2)
                val p2Type = p2.type as? ClassOrInterfaceType ?: continue
                if (!matchesType(p2Type.nameWithScope, "java.util.List")) continue
                val typeArgs = p2Type.typeArguments.orElse(null) ?: continue
                if (typeArgs.size != 1) continue
                val elemType = typeArgs[0]
                val elemStr = elemType.asString()
                if (elemStr == "net.minecraft.util.text.ITextComponent" ||
                    (isOwned("ITextComponent", "net.minecraft.util.text.ITextComponent") && elemStr == "ITextComponent")
                ) {
                    val (es, ee) = bounds(elemType)
                    addEdit(es, ee, "String")
                    itemAddInfoTooltipParamByMethod[m] = p2.nameAsString
                }
            }
        }
        // Same-class helper methods returning owned CompoundNBT / NBTTagCompound (e.g. `getOrCreateTag(stack)`)
        val compoundNbtReturnMethodsByClass = linkedMapOf<ClassOrInterfaceDeclaration, Set<String>>()
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val names = cls.methods.groupBy { it.nameAsString }.values.mapNotNull { it.singleOrNull() }.filter { m ->
                val rt = m.typeAsString
                rt == "net.minecraft.nbt.CompoundNBT" || rt == "net.minecraft.nbt.NBTTagCompound" ||
                    (isOwned("CompoundNBT", "net.minecraft.nbt.CompoundNBT") && rt == "CompoundNBT")
            }.map { it.nameAsString }.toSet()
            if (names.isNotEmpty()) compoundNbtReturnMethodsByClass[cls] = names
        }
        // Owned Goal subclasses: 0-arg `void tick()` -> Forge 1.12.2 `EntityAIBase.updateTask()`
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val extendsGoal = cls.extendedTypes.any { ext ->
                val n = ext.nameWithScope
                n == "net.minecraft.entity.ai.goal.Goal" || n == "net.minecraft.entity.ai.EntityAIBase" || (hasGoalImport && n == "Goal")
            }
            if (!extendsGoal) continue
            for (m in cls.methods) {
                if (m.nameAsString == "tick" && m.parameters.isEmpty() && m.typeAsString == "void") {
                    val (ns, ne) = bounds(m.name)
                    addEdit(ns, ne, "updateTask")
                }
            }
        }
        // Unwrap forward-route Item.setDamage reentrancy guard:
        // `if (!...ModporterLegacyWorldCompat.enterItemSetDamage(Owner.class, stack)) { super.setDamage(stack, dmg); return; } try { ... } finally { ...exitItemSetDamage(Owner.class, stack); }`
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.nameAsString != "setDamage" || m.parameters.size != 2 || m.typeAsString != "void") continue
            val body = m.body.orElse(null) ?: continue
            if (body.statements.size != 2) continue
            val s0 = body.statements[0] as? com.github.javaparser.ast.stmt.IfStmt ?: continue
            val s1 = body.statements[1] as? com.github.javaparser.ast.stmt.TryStmt ?: continue
            val owner = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (owner !in itemSubclasses) continue
            val stack = m.getParameter(0).nameAsString
            val damage = m.getParameter(1).nameAsString
            val neg = s0.condition as? com.github.javaparser.ast.expr.UnaryExpr ?: continue
            val enter = neg.expression as? MethodCallExpr ?: continue
            if (enter.nameAsString != "enterItemSetDamage") continue
            val bridge = enter.scope.orElse(null)?.toString() ?: continue
            if (bridge.substringAfterLast('.') != "ModporterLegacyWorldCompat") continue
            val args = "${owner.nameAsString}.class, $stack"
            val guard = s0.thenStmt as? BlockStmt
            val stackType = m.getParameter(0).typeAsString
            require(isGeneratedBridge(bridge, "ModporterLegacyWorldCompat") &&
                (stackType == "net.minecraft.item.ItemStack" || (stackType == "ItemStack" && isOwned(stackType, "net.minecraft.item.ItemStack"))) &&
                m.getParameter(1).typeAsString == "int" &&
                neg.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT &&
                enter.toString() == "$bridge.enterItemSetDamage($args)" &&
                s0.elseStmt.isEmpty && guard?.statements?.map { it.toString() } == listOf("super.setDamage($stack, $damage);", "return;") &&
                s1.catchClauses.isEmpty() && s1.resources.isEmpty() &&
                s1.finallyBlock.orElse(null)?.statements?.singleOrNull()?.toString() == "$bridge.exitItemSetDamage($args);"
            ) { "Modified setDamage guard cannot be removed safely" }
            val (s0s, _) = bounds(s0)
            val (ts, te) = bounds(s1.tryBlock)
            val (_, s1e) = bounds(s1)
            addEdit(s0s, ts + 1, "")
            addEdit(te - 1, s1e, "")
        }
        // Forward-route shim inverse for Forge 1.12.2 IEntityOwnable:
        // `((x) instanceof <pkg>.ModporterLegacyWorldCompat.IEntityOwnable || (x) instanceof net.minecraft.entity.passive.TameableEntity || (x) instanceof net.minecraft.entity.passive.horse.AbstractHorseEntity)`
        // -> `(x instanceof net.minecraft.entity.IEntityOwnable)`
        for (be in unit.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java)) {
            if (be.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.OR) continue
            val rightIo = unwrapEnclosed(be.right) as? com.github.javaparser.ast.expr.InstanceOfExpr ?: continue
            if ((rightIo.type as? ClassOrInterfaceType)?.nameWithScope != "net.minecraft.entity.passive.horse.AbstractHorseEntity") continue
            val leftOr = unwrapEnclosed(be.left) as? com.github.javaparser.ast.expr.BinaryExpr ?: continue
            if (leftOr.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.OR) continue
            val midIo = unwrapEnclosed(leftOr.right) as? com.github.javaparser.ast.expr.InstanceOfExpr ?: continue
            val firstIo = unwrapEnclosed(leftOr.left) as? com.github.javaparser.ast.expr.InstanceOfExpr ?: continue
            if ((midIo.type as? ClassOrInterfaceType)?.nameWithScope != "net.minecraft.entity.passive.TameableEntity") continue
            val firstType = (firstIo.type as? ClassOrInterfaceType)?.nameWithScope ?: continue
            if (!generatedMember(firstType, "ModporterLegacyWorldCompat", "IEntityOwnable")) continue
            val e1 = unwrapEnclosed(firstIo.expression) ?: continue
            val e2 = unwrapEnclosed(midIo.expression) ?: continue
            val e3 = unwrapEnclosed(rightIo.expression) ?: continue
            if (e1.toString() == e2.toString() && e1.toString() == e3.toString() && isSideEffectFreeExpr(e1)) {
                val (bs, bend) = bounds(be)
                addEdit(bs, bend, "$e1 instanceof net.minecraft.entity.IEntityOwnable")
            }
        }
        // Replace only delimiters. The original receiver and three argument
        // ranges stay available to the normal, ownership-checked AST edits.
        val usedNames = unit.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
            .mapTo(mutableSetOf()) { it.identifier }
        fun freshName(base: String): String {
            var candidate = base
            var suffix = 0
            while (!usedNames.add(candidate)) candidate = base + (++suffix)
            return candidate
        }
        for (stmt in unit.findAll(ExpressionStmt::class.java)) {
            val mc = stmt.expression as? MethodCallExpr ?: continue
            if (mc.nameAsString != "setMotion" || mc.arguments.size != 3) continue
            val sc = mc.scope.orElse(null) ?: continue
            if (!isOwnedEntityScopeExpr(sc)) continue
            val entity = freshName("_mpMotEnt")
            val axes = listOf("X", "Y", "Z").associateWith { freshName("_mpMot$it") }
            val (start, end) = bounds(stmt)
            val (receiverStart, receiverEnd) = bounds(sc)
            addEdit(start, receiverStart, "{ final net.minecraft.entity.Entity $entity = ")
            var previousEnd = receiverEnd
            for ((index, temporary) in axes.values.withIndex()) {
                val (argStart, argEnd) = bounds(mc.getArgument(index))
                addEdit(previousEnd, argStart, "; final double $temporary = ")
                previousEnd = argEnd
            }
            val writes = axes.entries.joinToString(" ") { (axis, value) -> "$entity.motion$axis = $value;" }
            addEdit(previousEnd, end, "; $writes }")
        }
        fun isOwnedEnderDragonExpr(expr: Expression?): Boolean {
            val u = unwrapEnclosed(expr) ?: return false
            if (u is NameExpr && receiverType(u) in setOf("net.minecraft.entity.boss.dragon.EnderDragonEntity", "net.minecraft.entity.boss.EntityDragon")) return true
            if (u is com.github.javaparser.ast.expr.CastExpr) {
                val t = u.typeAsString
                return t == "net.minecraft.entity.boss.dragon.EnderDragonEntity" ||
                    t == "net.minecraft.entity.boss.EntityDragon" ||
                    (t == "EnderDragonEntity" && isOwned("EnderDragonEntity", "net.minecraft.entity.boss.dragon.EnderDragonEntity")) ||
                    (t == "EntityDragon" && isOwned("EntityDragon", "net.minecraft.entity.boss.EntityDragon"))
            }
            return false
        }
        fun isOwnedFontRendererExpr(expr: Expression?): Boolean {
            if (expr == null) return false
            if (expr is NameExpr && receiverType(expr) == "net.minecraft.client.gui.FontRenderer") return true
            if (expr is FieldAccessExpr && expr.nameAsString == "fontRenderer" && isMinecraftScopeExpr(expr.scope)) return true
            return false
        }
        fun isNewMatrixStackExpr(expr: Expression): Boolean {
            if (expr !is ObjectCreationExpr || expr.arguments.isNotEmpty()) return false
            val tFull = expr.type.nameWithScope
            val tSimple = expr.type.nameAsString
            return tFull == "com.mojang.blaze3d.matrix.MatrixStack" || (hasMatrixStackImport && tSimple == "MatrixStack")
        }
        // Owned `world.dimension() == World.END|OVERWORLD|NETHER` -> `world.provider.getDimension() == 1|0|-1`
        for (be in unit.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java)) {
            if (be.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS &&
                be.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS
            ) continue
            fun dimConstToId(e: Expression): Int? {
                if (e !is FieldAccessExpr) return null
                val sc = e.scope.toString()
                if (!((hasWorldImport && sc == "World") || sc == "net.minecraft.world.World")) return null
                return when (e.nameAsString) {
                    "OVERWORLD" -> 0
                    "NETHER", "THE_NETHER" -> -1
                    "END", "THE_END" -> 1
                    else -> null
                }
            }
            fun isOwnedWorldDimensionCall(e: Expression): MethodCallExpr? {
                if (e !is MethodCallExpr || e.nameAsString != "dimension" || e.arguments.isNotEmpty()) return null
                val sc = e.scope.orElse(null)
                return if (sc is NameExpr && receiverType(sc) in worldTypes) e else null
            }
            val (dimCall, dimConst, dimId) = when {
                isOwnedWorldDimensionCall(be.left) != null && dimConstToId(be.right) != null ->
                    Triple(isOwnedWorldDimensionCall(be.left)!!, be.right, dimConstToId(be.right)!!)
                isOwnedWorldDimensionCall(be.right) != null && dimConstToId(be.left) != null ->
                    Triple(isOwnedWorldDimensionCall(be.right)!!, be.left, dimConstToId(be.left)!!)
                else -> continue
            }
            val (ns, _) = bounds(dimCall.name)
            val (_, ce) = bounds(dimCall)
            addEdit(ns, ce, "provider.getDimension()")
            val (cs, ceConst) = bounds(dimConst)
            addEdit(cs, ceConst, dimId.toString())
        }
        for (mc in unit.findAll(MethodCallExpr::class.java)) {
            if (isInsideRemovedDeferredField(mc, localDeferred)) continue
            val scope = mc.scope.orElse(null)
            // CompoundNBT.putX/getX/contains/remove (owned variable, `ownedEntity.getPersistentData()`, `ownedStack.getTag()`, or same-class CompoundNBT-returning method)
            val enclosingClsForNbt = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val isOwnedNbtScope = (scope is NameExpr && receiverType(scope) == "net.minecraft.nbt.CompoundNBT") ||
                (scope is MethodCallExpr && scope.nameAsString == "getPersistentData" && scope.arguments.isEmpty() &&
                    scope.scope.map { it is NameExpr && receiverType(it) in entityTypes }.orElse(false)) ||
                (scope is MethodCallExpr && scope.nameAsString == "getTag" && scope.arguments.isEmpty() &&
                    scope.scope.map { it is NameExpr && receiverType(it) == "net.minecraft.item.ItemStack" }.orElse(false)) ||
                (scope is MethodCallExpr && scope.scope.isEmpty && enclosingClsForNbt != null &&
                    scope.nameAsString in compoundNbtReturnMethodsByClass[enclosingClsForNbt].orEmpty())
            if (isOwnedNbtScope) {
                val mapped = nbtMethodRenames[mc.nameAsString]
                if (mapped != null) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, mapped)
                }
            }
            // Owned LivingEntity / PlayerEntity Mojmap potion, attribute & knockback methods -> Forge 1.12.2 EntityLivingBase
            if (scope is NameExpr && receiverType(scope) in livingTypes) {
                val mapped = livingPotionMethodRenames[mc.nameAsString]
                if (mapped != null) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, mapped)
                } else if (mc.nameAsString == "getAttribute" && mc.arguments.size == 1) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getEntityAttribute")
                } else if (mc.nameAsString in setOf("knockback", "applyKnockback") && mc.arguments.size == 3) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "knockBack")
                    val (a0s, _) = bounds(mc.getArgument(0))
                    addEdit(a0s, a0s, "null, ")
                }
            }
            // Owned IAttributeInstance chained `.getAttribute(a).getValue()` -> `.getEntityAttribute(a).getAttributeValue()`
            if (mc.nameAsString == "getValue" && mc.arguments.isEmpty() &&
                scope is MethodCallExpr && scope.nameAsString in setOf("getAttribute", "getEntityAttribute") &&
                scope.arguments.size == 1 &&
                scope.scope.map { it is NameExpr && receiverType(it) in livingTypes }.orElse(false)
            ) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getAttributeValue")
            }
            // Owned RenderGameOverlayEvent.getWindow() -> getResolution()
            if (mc.nameAsString == "getWindow" && mc.arguments.isEmpty() &&
                scope is NameExpr && isOverlayReceiver(scope)
            ) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getResolution")
            }
            // Owned Item.addInformation tooltip.add([idx,] new StringTextComponent(str)) -> unwrap to String
            if (mc.nameAsString == "add" && mc.arguments.size in 1..2 && scope is NameExpr) {
                val enclM = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (enclM != null && itemAddInfoTooltipParamByMethod[enclM] == scope.nameAsString) {
                    val stc = isSingleArgStringTextCtor(mc.arguments.last())
                    if (stc != null) {
                        val (os, oe) = bounds(stc)
                        val (as_, ae) = bounds(stc.getArgument(0))
                        addEdit(os, as_, "")
                        addEdit(ae, oe, "")
                    }
                }
            }
            // Owned DamageSource.getDirectEntity() -> getImmediateSource()
            if (mc.nameAsString == "getDirectEntity" && mc.arguments.isEmpty() && scope != null) {
                val isOwnedDs = (scope is NameExpr && receiverType(scope) == "net.minecraft.util.DamageSource") ||
                    (scope is MethodCallExpr && scope.nameAsString == "getSource" && scope.arguments.isEmpty() &&
                        scope.scope.map { it is NameExpr && isOwnedEntityEventVar(scope, it.nameAsString) }.orElse(false))
                if (isOwnedDs) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getImmediateSource")
                }
            }
            if (mc.nameAsString == "isRemote" && mc.arguments.isEmpty() && scope is MethodCallExpr &&
                scope.nameAsString == "getWorld" && scope.arguments.isEmpty() &&
                scope.scope.map { it is NameExpr && receiverType(it) == "net.minecraftforge.event.world.BlockEvent.BreakEvent" }.orElse(false)
            ) {
                val (_, endScope) = bounds(scope)
                val (_, endCall) = bounds(mc)
                addEdit(endScope, endCall, ".isRemote")
            }
            // Owned BlockState methods -> Forge 1.12.2 IBlockState
            fun isOwnedBlockStateExpr(expr: Expression?): Boolean {
                val u = unwrapEnclosed(expr) ?: return false
                if (u is NameExpr && receiverType(u) in setOf("net.minecraft.block.BlockState", "net.minecraft.block.state.IBlockState")) return true
                if (u is MethodCallExpr && u.nameAsString == "getBlockState" && u.arguments.size == 1 &&
                    u.scope.map { it is NameExpr && receiverType(it) in worldTypes }.orElse(false)
                ) return true
                if (u is MethodCallExpr && u.nameAsString in setOf("with", "withProperty") && u.arguments.size == 2) {
                    return isOwnedBlockStateExpr(u.scope.orElse(null))
                }
                return false
            }
            if (isOwnedBlockStateExpr(scope)) {
                when {
                    mc.nameAsString == "get" && mc.arguments.size == 1 -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getValue")
                    }
                    mc.nameAsString == "with" && mc.arguments.size == 2 -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "withProperty")
                    }
                    mc.nameAsString == "getValues" && mc.arguments.isEmpty() -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getProperties")
                    }
                    mc.nameAsString == "hasProperty" && mc.arguments.size == 1 -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getPropertyKeys().contains")
                    }
                    mc.nameAsString == "isSolid" && mc.arguments.isEmpty() -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getMaterial().isSolid")
                    }
                }
            }
            // Owned TameableEntity.isQueuedToSit() -> isSitting()
            if (scope is NameExpr && receiverType(scope) in setOf("net.minecraft.entity.passive.TameableEntity", "net.minecraft.entity.passive.EntityTameable") && mc.arguments.isEmpty() && mc.nameAsString == "isQueuedToSit") {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "isSitting")
            }
            // Owned World.getGameTime() -> getTotalWorldTime()
            if (scope is NameExpr && receiverType(scope) in worldTypes && mc.arguments.isEmpty() && mc.nameAsString == "getGameTime") {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getTotalWorldTime")
            }
            // Owned Entity.entityDropItem(ItemStack) (1-arg 1.16.5) -> entityDropItem(ItemStack, 0.0F) (2-arg 1.12.2)
            if (isOwnedEntityScopeExpr(scope) && mc.nameAsString == "entityDropItem" && mc.arguments.size == 1) {
                val (_, a0e) = bounds(mc.getArgument(0))
                addEdit(a0e, a0e, ", 0.0F")
            }
            // Owned Entity.getPosX/Y/Z() -> .posX/Y/Z, getPersistentData() -> getEntityData(), isSecondaryUseActive()/isCrouching() -> isSneaking(), isAlive() -> isEntityAlive(), getBoundingBox() -> getEntityBoundingBox(), kill() -> onKillCommand()
            if (isOwnedEntityScopeExpr(scope) && mc.arguments.isEmpty()) {
                val fieldMapped = entityPosFieldRenames[mc.nameAsString]
                if (fieldMapped != null) {
                    val (ns, _) = bounds(mc.name)
                    val (_, ce) = bounds(mc)
                    addEdit(ns, ce, fieldMapped)
                } else when (mc.nameAsString) {
                    "getPersistentData" -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getEntityData")
                    }
                    "isSecondaryUseActive", "isCrouching" -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "isSneaking")
                    }
                    "isAlive" -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "isEntityAlive")
                    }
                    "blockPosition" -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getPosition")
                    }
                    "getBoundingBox" -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getEntityBoundingBox")
                    }
                    "kill" -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "onKillCommand")
                    }
                    "getHeight" -> {
                        val (ns, _) = bounds(mc.name)
                        val (_, ce) = bounds(mc)
                        addEdit(ns, ce, "height")
                    }
                }
            }
            // Owned World.getEntitiesOfClass(cls, aabb) -> getEntitiesWithinAABB(cls, aabb)
            if (scope is NameExpr && receiverType(scope) in worldTypes && mc.arguments.size == 2 &&
                mc.nameAsString == "getEntitiesOfClass"
            ) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getEntitiesWithinAABB")
            }
            // Owned EnderDragonEntity.getDragonFight() -> getFightManager()
            if (isOwnedEnderDragonExpr(scope) && mc.arguments.isEmpty() && mc.nameAsString == "getDragonFight") {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getFightManager")
            }
            // Owned DragonFightManager.setDragonKilled(dragon) -> processDragonDeath(dragon)
            if (scope is NameExpr && receiverType(scope) == "net.minecraft.world.end.DragonFightManager" && mc.arguments.size == 1 &&
                mc.nameAsString == "setDragonKilled"
            ) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "processDragonDeath")
            }
            // Owned AxisAlignedBB.inflate(...) -> grow(...)
            if (mc.nameAsString == "inflate" && mc.arguments.size in setOf(1, 3) && scope != null) {
                val isOwnedAabb = (scope is NameExpr && receiverType(scope) == "net.minecraft.util.math.AxisAlignedBB") ||
                    (scope is MethodCallExpr && scope.nameAsString in setOf("getBoundingBox", "getEntityBoundingBox") &&
                        scope.arguments.isEmpty() && isOwnedEntityScopeExpr(scope.scope.orElse(null)))
                if (isOwnedAabb) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "grow")
                }
            }
            // Owned FontRenderer.drawString[WithShadow](new MatrixStack(), text, x, y, color) -> drop arg 0
            if (mc.nameAsString in setOf("drawString", "drawStringWithShadow") && mc.arguments.size == 5 &&
                isOwnedFontRendererExpr(scope) && isNewMatrixStackExpr(mc.getArgument(0))
            ) {
                loweredMatrixStackNodes += mc.getArgument(0)
                val (a0s, _) = bounds(mc.getArgument(0))
                val (a1s, _) = bounds(mc.getArgument(1))
                addEdit(a0s, a1s, "")
            }
            // Owned Effect.get(int) -> Potion.getPotionById(int)
            if (mc.nameAsString == "get" && mc.arguments.size == 1 && scope != null) {
                val scStr = scope.toString()
                if ((hasEffectImport && scStr == "Effect") || scStr == "net.minecraft.potion.Effect") {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getPotionById")
                }
            }
            // Owned Style.setFormatting / applyFormat / withColor(TextFormatting) -> setColor(...)
            if (mc.nameAsString in setOf("setFormatting", "applyFormat", "withColor") && mc.arguments.size == 1 &&
                isOwnedStyleExpr(scope)
            ) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "setColor")
            }
            // Forward-route shim inverse: ModporterLegacyWorldCompat.getOwner(x) / getOwnerId(x) -> ((IEntityOwnable) x).getOwner()/getOwnerId()
            if (mc.nameAsString in setOf("getOwner", "getOwnerId") && mc.arguments.size == 1 && scope != null) {
                val scStr = scope.toString()
                if (isGeneratedBridge(scStr, "ModporterLegacyWorldCompat")) {
                    val arg = mc.getArgument(0)
                    val (ms, me) = bounds(mc)
                    addEdit(ms, me, "((net.minecraft.entity.IEntityOwnable) ($arg)).${mc.nameAsString}()")
                }
            }
            // Owned Screen.hasControlDown()/hasShiftDown()/hasAltDown() -> GuiScreen.isCtrlKeyDown()/isShiftKeyDown()/isAltKeyDown()
            if (mc.arguments.isEmpty() && scope != null && mc.nameAsString in setOf("hasControlDown", "hasShiftDown", "hasAltDown")) {
                val scStr = scope.toString()
                if ((hasScreenImport && scStr == "Screen") || scStr == "net.minecraft.client.gui.screen.Screen") {
                    val (ns, ne) = bounds(mc.name)
                    val mappedKey = when (mc.nameAsString) {
                        "hasControlDown" -> "isCtrlKeyDown"
                        "hasShiftDown" -> "isShiftKeyDown"
                        else -> "isAltKeyDown"
                    }
                    addEdit(ns, ne, mappedKey)
                }
            }
            // Owned mc.ingameGUI.setOverlayMessage(new StringTextComponent(x), animate) -> unwrap forward-route StringTextComponent wrapper
            if (mc.nameAsString == "setOverlayMessage" && mc.arguments.size == 2 &&
                scope is FieldAccessExpr && scope.nameAsString == "ingameGUI" && isMinecraftScopeExpr(scope.scope)
            ) {
                val stc = isSingleArgStringTextCtor(mc.getArgument(0))
                if (stc != null) {
                    val (os, oe) = bounds(stc)
                    val (as_, ae) = bounds(stc.getArgument(0))
                    addEdit(os, as_, "")
                    addEdit(ae, oe, "")
                }
            }
            // Owned ItemTooltipEvent.getToolTip().add([idx,] new StringTextComponent(str)) -> unwrap to String (1.12.2 tooltips are List<String>)
            if (mc.nameAsString == "add" && mc.arguments.size in 1..2 &&
                scope is MethodCallExpr && scope.nameAsString == "getToolTip" && scope.arguments.isEmpty() &&
                scope.scope.map { it is NameExpr && receiverType(it) == "net.minecraftforge.event.entity.player.ItemTooltipEvent" }.orElse(false)
            ) {
                val stc = isSingleArgStringTextCtor(mc.arguments.last())
                if (stc != null) {
                    val (os, oe) = bounds(stc)
                    val (as_, ae) = bounds(stc.getArgument(0))
                    addEdit(os, as_, "")
                    addEdit(ae, oe, "")
                }
            }
            // Owned AbstractGui.blit(new MatrixStack(), x, y, u, v, w, h, tw, th) -> Gui.drawModalRectWithCustomSizedTexture(x, y, u, v, w, h, tw, th)
            if (mc.nameAsString == "blit" && mc.arguments.size == 9 && scope != null && isNewMatrixStackExpr(mc.getArgument(0))) {
                val scStr = scope.toString()
                if ((hasAbstractGuiImport && scStr == "AbstractGui") || scStr == "net.minecraft.client.gui.AbstractGui") {
                    loweredMatrixStackNodes += mc.getArgument(0)
                    val (ns, _) = bounds(mc.name)
                    val (a1s, _) = bounds(mc.getArgument(1))
                    addEdit(ns, a1s, "drawModalRectWithCustomSizedTexture(")
                }
            }
            // Owned KeyBinding.getKey().getKeyCode() -> kb.getKeyCode()
            if (mc.nameAsString == "getKeyCode" && mc.arguments.isEmpty() && scope is MethodCallExpr &&
                scope.nameAsString == "getKey" && scope.arguments.isEmpty() &&
                scope.scope.map { it is NameExpr && receiverType(it) == "net.minecraft.client.settings.KeyBinding" }.orElse(false)
            ) {
                val (_, scEnd) = bounds(scope.scope.get())
                val (_, ce) = bounds(mc)
                addEdit(scEnd, ce, ".getKeyCode()")
            }
            // Owned GoalSelector.addGoal/removeGoal -> EntityAITasks.addTask/removeTask
            if (mc.nameAsString in setOf("addGoal", "removeGoal") && scope != null) {
                val isOwnedGs = (scope is NameExpr && receiverType(scope) in setOf("net.minecraft.entity.ai.goal.GoalSelector", "net.minecraft.entity.ai.EntityAITasks")) ||
                    (scope is FieldAccessExpr && scope.nameAsString in setOf("goalSelector", "targetSelector") &&
                        scope.scope is NameExpr && receiverType(scope.scope as NameExpr) in livingTypes)
                if (isOwnedGs) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, if (mc.nameAsString == "addGoal") "addTask" else "removeTask")
                }
            }
            // Forward-route shim inverse: ModporterLegacyWorldCompat.worldProvider(w).getBiome(pos) -> w.getBiome(pos)
            if (mc.nameAsString == "getBiome" && mc.arguments.size == 1 && scope is MethodCallExpr &&
                scope.nameAsString == "worldProvider" && scope.arguments.size == 1 &&
                isSideEffectFreeExpr(scope.getArgument(0))
            ) {
                val wpSc = scope.scope.orElse(null)?.toString().orEmpty()
                if (isGeneratedBridge(wpSc, "ModporterLegacyWorldCompat")) {
                    val (ss, se) = bounds(scope)
                    val (w0s, w0e) = bounds(scope.getArgument(0))
                    addEdit(ss, w0s, "")
                    addEdit(w0e, se, "")
                }
            }
            // Forward-route shim inverses: WorldCompat, ResourceLocations, Models, Registries, BlockEnums, ModBusRegistrations, LootContext.Builder
            if (mc.nameAsString == "build" && mc.arguments.size == 1) {
                val a0Str = mc.getArgument(0).toString()
                if (a0Str.substringAfterLast('.') == "LEGACY_LOOT_PARAMETER_SET" &&
                    a0Str.substringBeforeLast('.').substringAfterLast('.') == "ModporterLegacyWorldCompat"
                ) {
                    require(isLootBuilder(scope) && isGeneratedBridge(a0Str.substringBeforeLast('.'), "ModporterLegacyWorldCompat")) {
                        "Unproven legacy LootContext.Builder or parameter set"
                    }
                    val (a0s, a0e) = bounds(mc.getArgument(0))
                    addEdit(a0s, a0e, "")
                }
            }
            if (mc.nameAsString == "withNullableParameter" && mc.arguments.size == 2 && scope != null) {
                val a0 = mc.getArgument(0)
                if (a0 is FieldAccessExpr) {
                    val lpSc = a0.scope.toString()
                    val isOwnedLp = lpSc == "net.minecraft.loot.LootParameters" || (hasLootParamsImport && lpSc == "LootParameters")
                    val mapped = if (isOwnedLp && isLootBuilder(scope)) when (a0.nameAsString) {
                        "LAST_DAMAGE_PLAYER" -> "withPlayer"
                        "THIS_ENTITY" -> "withLootedEntity"
                        "DAMAGE_SOURCE" -> "withDamageSource"
                        else -> null
                    } else null
                    if (mapped != null) {
                        loweredLootParamNodes += a0
                        val (ns, _) = bounds(mc.name)
                        val (a1s, _) = bounds(mc.getArgument(1))
                        addEdit(ns, a1s, "$mapped(")
                    }
                }
            }
            if (mc.nameAsString == "toAxis" && mc.arguments.isEmpty() && scope != null) {
                val innerFa = unwrapEnclosed(scope) as? FieldAccessExpr
                if (innerFa != null && innerFa.nameAsString in setOf("X", "Y", "Z", "NONE") &&
                    generatedMember(innerFa.scope.toString(), "ModporterLegacyBlockEnums", "BlockLogEnumAxis")
                ) {
                    val (ms, me) = bounds(mc)
                    val (fs, fe) = bounds(innerFa)
                    addEdit(ms, fs, "")
                    addEdit(fe, me, "")
                }
            }
            if (scope != null) {
                val scStr = scope.toString()
                if (isGeneratedBridge(scStr, "ModporterModBusRegistrations")) {
                    when {
                        mc.arguments.size == 2 && mc.nameAsString in setOf("setCreativeTab", "noopTranslationKey", "setItemMaxStackSize", "setItemMaxDamage") -> {
                            val mapped = when (mc.nameAsString) {
                                "setCreativeTab" -> "setCreativeTab"
                                "noopTranslationKey" -> "setTranslationKey"
                                "setItemMaxStackSize" -> "setMaxStackSize"
                                else -> "setMaxDamage"
                            }
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".$mapped(")
                        }
                        mc.arguments.size == 2 && mc.nameAsString == "getMutableBiomeSpawnList" && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".getSpawnableList(")
                        }
                        mc.arguments.size == 1 && mc.nameAsString == "getEntityKey" -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, _) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "net.minecraft.entity.EntityList.getKey(")
                        }
                    }
                }
                if ((isGeneratedBridge(scStr, "ModporterLegacyResourceLocations")) &&
                    mc.nameAsString == "of" && mc.arguments.size in 1..2
                ) {
                    val (ms, _) = bounds(mc)
                    val (a0s, _) = bounds(mc.getArgument(0))
                    addEdit(ms, a0s, "new net.minecraft.util.ResourceLocation(")
                }
                if ((isGeneratedBridge(scStr, "ModporterLegacyModels")) &&
                    mc.nameAsString == "setCustomModelResourceLocation" && mc.arguments.size == 3
                ) {
                    val (ss, se) = bounds(scope)
                    addEdit(ss, se, "net.minecraftforge.client.model.ModelLoader")
                }
                if ((isGeneratedBridge(scStr, "ModporterLegacyRegistries")) &&
                    mc.arguments.isEmpty()
                ) {
                    val regTarget = when (mc.nameAsString) {
                        "blocks" -> "net.minecraft.block.Block.REGISTRY"
                        "items" -> "net.minecraft.item.Item.REGISTRY"
                        "biomes" -> "net.minecraft.world.biome.Biome.REGISTRY"
                        "enchantments" -> "net.minecraft.enchantment.Enchantment.REGISTRY"
                        "potions" -> "net.minecraft.potion.Potion.REGISTRY"
                        "sounds" -> "net.minecraft.util.SoundEvent.REGISTRY"
                        else -> null
                    }
                    if (regTarget != null) {
                        val (ms, me) = bounds(mc)
                        addEdit(ms, me, regTarget)
                    }
                }
                if (isGeneratedBridge(scStr, "ModporterLegacyWorldCompat")) {
                    when {
                        mc.nameAsString == "asStringTooltipList" && mc.arguments.size == 1 -> {
                            val (ms, me) = bounds(mc)
                            val (as_, ae) = bounds(mc.getArgument(0))
                            addEdit(ms, as_, "")
                            addEdit(ae, me, "")
                        }
                        mc.nameAsString == "getLoadedEntities" && mc.arguments.size == 1 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, me) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, me, ".loadedEntityList")
                        }
                        mc.nameAsString == "dimensionId" && mc.arguments.size == 1 &&
                            mc.getArgument(0) is NameExpr && receiverType(mc.getArgument(0) as NameExpr) in entityTypes -> {
                            val (ms, me) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, me, ".dimension")
                        }
                        mc.nameAsString == "getServerWorld" && mc.arguments.size == 2 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".getWorld(")
                        }
                        mc.nameAsString == "changeDimension" && mc.arguments.size == 3 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".changeDimension(")
                        }
                        mc.nameAsString == "spawnEntity" && mc.arguments.size == 2 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".spawnEntity(")
                        }
                        mc.nameAsString == "displayGUIChest" && mc.arguments.size == 2 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".displayGUIChest(")
                        }
                        mc.nameAsString == "getEventPlayer" && mc.arguments.size == 1 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, me) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, me, ".getPlayer()")
                        }
                        mc.nameAsString == "getEventHand" && mc.arguments.size == 1 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, me) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, me, ".getHand()")
                        }
                        mc.nameAsString == "getLootTableManager" && mc.arguments.size == 1 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, me) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, me, ".getLootTableManager()")
                        }
                        mc.nameAsString == "getItemByNameOrId" && mc.arguments.size == 1 -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, _) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "net.minecraft.item.Item.getByNameOrId(")
                        }
                        mc.nameAsString == "getSpawnEggEntityId" && mc.arguments.size == 1 -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, _) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "net.minecraft.item.ItemMonsterPlacer.getNamedIdFrom(")
                        }
                        mc.nameAsString == "getTaskEntries" && mc.arguments.size == 1 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, me) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, me, ".taskEntries")
                        }
                        mc.nameAsString == "isBiome" && mc.arguments.size == 2 -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "(")
                            addEdit(a0e, a1s, " == ")
                        }
                        mc.nameAsString == "growBlock" && mc.arguments.size == 5 -> {
                            val a0 = mc.getArgument(0)
                            val unwrappedA0 = unwrapEnclosed(a0)
                            val allowedReceiver = isSideEffectFreeExpr(a0) ||
                                (unwrappedA0 is com.github.javaparser.ast.expr.CastExpr && isSideEffectFreeExpr(unwrappedA0.expression))
                            if (allowedReceiver) {
                                val (ms, _) = bounds(mc)
                                val (a0s, a0e) = bounds(a0)
                                val (a1s, _) = bounds(mc.getArgument(1))
                                val needsParens = a0 is com.github.javaparser.ast.expr.CastExpr
                                addEdit(ms, a0s, if (needsParens) "(" else "")
                                addEdit(a0e, a1s, if (needsParens) ").grow(" else ".grow(")
                            }
                        }
                        mc.nameAsString == "getBlockDrops" && mc.arguments.size == 5 && isSideEffectFreeExpr(mc.getArgument(0)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a1s, _) = bounds(mc.getArgument(1))
                            addEdit(ms, a0s, "")
                            addEdit(a0e, a1s, ".getDrops(")
                        }
                        mc.nameAsString == "collectBlockDrops" && mc.arguments.size == 6 && isSideEffectFreeExpr(mc.getArgument(1)) -> {
                            val (ms, _) = bounds(mc)
                            val (a0s, a0e) = bounds(mc.getArgument(0))
                            val (a2s, _) = bounds(mc.getArgument(2))
                            addEdit(ms, a0s, "${mc.getArgument(1)}.getDrops(")
                            addEdit(a0e, a2s, ", ")
                        }
                    }
                }
            }
            // Forward-route shim inverse: ModporterLegacyWorldCompat.getChunkBiome(chunk, pos, ModporterLegacyWorldCompat.worldProvider(world).getBiomeProvider())
            if (mc.nameAsString == "getChunkBiome" && mc.arguments.size == 3 && scope != null) {
                val scStr = scope.toString()
                if (isGeneratedBridge(scStr, "ModporterLegacyWorldCompat")) {
                    val bpCall = mc.getArgument(2) as? MethodCallExpr
                    val wpCall = bpCall?.scope?.orElse(null) as? MethodCallExpr
                    val wpSc = wpCall?.scope?.orElse(null)?.toString().orEmpty()
                    if (bpCall != null && bpCall.nameAsString == "getBiomeProvider" && bpCall.arguments.isEmpty() &&
                        wpCall != null && wpCall.nameAsString == "worldProvider" && wpCall.arguments.size == 1 &&
                        (isGeneratedBridge(wpSc, "ModporterLegacyWorldCompat"))
                    ) {
                        val cArg = mc.getArgument(0)
                        val pArg = mc.getArgument(1)
                        val wArg = wpCall.getArgument(0)
                        if (isSideEffectFreeExpr(cArg) && isSideEffectFreeExpr(pArg) && isSideEffectFreeExpr(wArg)) {
                            val (ms, me) = bounds(mc)
                            addEdit(ms, me, "$cArg.getBiome($pArg, $wArg.getBiomeProvider())")
                        }
                    }
                }
            }
            // Fail closed on ModporterLegacyLoader.currentModMetadata() outside a PREINITIALIZATION lifecycle wrapper
            if (mc.nameAsString == "currentModMetadata" && mc.arguments.isEmpty() && scope != null) {
                val scStr = scope.toString()
                if (scStr == "ModporterLegacyLoader" || isGeneratedBridge(scStr, "ModporterLegacyLoader")) {
                    require(isGeneratedBridge(scStr, "ModporterLegacyLoader")) { "Unproven currentModMetadata() owner" }
                    val enclM = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val enclTry = enclM?.let { forwardLifecycleWrappers[it] }
                    val isPreInit = enclM?.body?.orElse(null)?.let {
                        extractForwardLifecycleEventSimple(it) == "FMLPreInitializationEvent"
                    } == true
                    if (enclTry == null || !isDescendantOf(mc, enclTry) || !isPreInit) {
                        throw IllegalArgumentException(
                            "ModporterLegacyLoader.currentModMetadata() outside a PREINITIALIZATION lifecycle method has no Forge 1.12.2 equivalent"
                        )
                    }
                    val (start, end) = bounds(mc)
                    val event = requireNotNull(enclM).getParameter(0).nameAsString
                    addEdit(start, end, "$event.getModMetadata()")
                }
            }
            // Owned SheepEntity / EntitySheep.isSheared() -> getSheared()
            if (scope is NameExpr && receiverType(scope) in setOf("net.minecraft.entity.passive.SheepEntity", "net.minecraft.entity.passive.EntitySheep") && mc.arguments.isEmpty() &&
                mc.nameAsString == "isSheared"
            ) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getSheared")
            }
            // Owned AbstractArrowEntity / EntityArrow.getShooter() -> .shootingEntity
            if (scope is NameExpr && receiverType(scope) in setOf("net.minecraft.entity.projectile.AbstractArrowEntity", "net.minecraft.entity.projectile.EntityArrow") && mc.arguments.isEmpty() &&
                mc.nameAsString == "getShooter"
            ) {
                val (ns, _) = bounds(mc.name)
                val (_, ce) = bounds(mc)
                addEdit(ns, ce, "shootingEntity")
            }
            // Owned ServerPlayerEntity.setExperienceLevels(n) -> addExperienceLevel(...)
            if (scope is NameExpr && receiverType(scope) in setOf("net.minecraft.entity.player.ServerPlayerEntity", "net.minecraft.entity.player.EntityPlayerMP") && mc.arguments.size == 1 &&
                mc.nameAsString == "setExperienceLevels"
            ) {
                val arg = mc.getArgument(0)
                val pName = scope.nameAsString
                val (ns, _) = bounds(mc.name)
                val (_, ce) = bounds(mc)
                if (arg.toString() == "$pName.experienceLevel") {
                    addEdit(ns, ce, "addExperienceLevel(0)")
                } else {
                    addEdit(ns, ce, "addExperienceLevel(($arg) - $pName.experienceLevel)")
                }
            }
            // Owned Entity.getName().getString() -> Entity.getName() (in 1.12.2 Entity.getName() already returns String)
            // Owned ITextComponent.getString() -> getUnformattedText() (variable, `new TranslationTextComponent(...)`, or `ownedEntity.getDisplayName().getString()`)
            if (mc.nameAsString == "getString" && mc.arguments.isEmpty() && scope != null) {
                val isEntityGetNameScope = scope is MethodCallExpr && scope.nameAsString == "getName" &&
                    scope.arguments.isEmpty() &&
                    scope.scope.map { it is NameExpr && receiverType(it) in entityTypes }.orElse(false)
                if (isEntityGetNameScope) {
                    val (_, scEnd) = bounds(scope)
                    val (_, mcEnd) = bounds(mc)
                    addEdit(scEnd, mcEnd, "")
                } else {
                    val isTextCtorScope = scope is ObjectCreationExpr && run {
                        val tFull = scope.type.nameWithScope
                        val tSimple = scope.type.nameAsString
                        tFull in setOf(
                            "net.minecraft.util.text.TranslationTextComponent",
                            "net.minecraft.util.text.StringTextComponent",
                            "net.minecraft.util.text.TextComponentTranslation",
                            "net.minecraft.util.text.TextComponentString",
                        ) || textComponentOwnedTypes.any { (s, f) -> tSimple == s && isOwned(s, f) }
                    }
                    val isTextScope = (scope is NameExpr && receiverType(scope) in textComponentTypes) ||
                        isTextCtorScope ||
                        (scope is MethodCallExpr && scope.nameAsString == "getDisplayName" && scope.arguments.isEmpty() &&
                            scope.scope.map { it is NameExpr && receiverType(it) in entityTypes }.orElse(false))
                    if (isTextScope) {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getUnformattedText")
                    }
                }
            }
            // Owned GuiScreenEvent.InitGuiEvent: getWidgetList() -> getButtonList(), removeWidget(w) -> getButtonList().remove(w), addWidget(w) -> getButtonList().add(w)
            if (scope is NameExpr && receiverType(scope) in initGuiEventTypes) {
                if (mc.nameAsString == "getWidgetList" && mc.arguments.isEmpty()) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getButtonList")
                } else if (mc.nameAsString == "removeWidget" && mc.arguments.size == 1) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getButtonList().remove")
                } else if (mc.nameAsString == "addWidget" && mc.arguments.size == 1) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getButtonList().add")
                }
            }
            // Owned ItemStack.getDamage()/getDamageValue() -> getItemDamage(), setDamage() -> setItemDamage(), isDamaged() -> isItemDamaged(), getXpRepairRatio() -> 2.0F
            if (scope is NameExpr && receiverType(scope) == "net.minecraft.item.ItemStack") {
                if (mc.arguments.isEmpty() && mc.nameAsString in setOf("getDamage", "getDamageValue")) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getItemDamage")
                } else if (mc.arguments.size == 1 && mc.nameAsString in setOf("setDamage", "setDamageValue")) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "setItemDamage")
                } else if (mc.arguments.isEmpty() && mc.nameAsString == "isDamaged") {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "isItemDamaged")
                } else if (mc.arguments.isEmpty() && mc.nameAsString in setOf("isDamageable", "isDamageableItem")) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "isItemStackDamageable")
                } else if (mc.arguments.isEmpty() && mc.nameAsString == "hasTag") {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "hasTagCompound")
                } else if (mc.arguments.isEmpty() && mc.nameAsString == "getTag") {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getTagCompound")
                } else if (mc.arguments.size == 1 && mc.nameAsString == "setTag") {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "setTagCompound")
                } else if (mc.arguments.isEmpty() && mc.nameAsString == "getXpRepairRatio") {
                    val (cs, ce) = bounds(mc)
                    addEdit(cs, ce, "2.0F")
                }
            }
            // Owned Forge FML gameevent.PlayerEvent.* .getPlayer() -> .player
            // Owned Forge entity.player.PlayerEvent / PlayerInteractEvent.getPlayer() -> getEntityPlayer()
            if (scope is NameExpr && mc.arguments.isEmpty() && mc.nameAsString == "getPlayer") {
                val resolvedType = resolveVarTypeInEnclosingScope(mc, scope.nameAsString)
                when {
                    resolvedType != null && isFmlGamePlayerEventType(resolvedType, importsBySimple) -> {
                        val (ns, _) = bounds(mc.name)
                        val (_, ce) = bounds(mc)
                        addEdit(ns, ce, "player")
                    }
                    resolvedType != null && isEntityPlayerEventType(resolvedType, importsBySimple) -> {
                        val (ns, ne) = bounds(mc.name)
                        addEdit(ns, ne, "getEntityPlayer")
                    }
                }
            }
            // Forge 1.12.2 TerminalTransformer$ExitVisitor prohibits direct System.exit(int) in mods
            // ("Use FMLCommonHandler.exitJava instead"). Rewrite unshadowed java.lang.System.exit(arg).
            if (mc.nameAsString == "exit" && mc.arguments.size == 1 && scope != null) {
                val s = scope.toString()
                val enclosingHasSystemField = mc.findAncestor(ClassOrInterfaceDeclaration::class.java)
                    .orElse(null)?.fields?.any { f -> f.variables.any { it.nameAsString == "System" } } == true
                val isJavaLangSystem = s == "java.lang.System" || (
                    s == "System" &&
                        (importsBySimple["System"] == null || importsBySimple["System"] == "java.lang.System") &&
                        "System" !in declaredClassNames &&
                        resolveVarTypeInEnclosingScope(mc, "System") == null &&
                        !enclosingHasSystemField
                    )
                if (isJavaLangSystem) {
                    val (ms, me) = bounds(mc)
                    val (as_, ae) = bounds(mc.getArgument(0))
                    val argText = source.substring(as_, ae)
                    addEdit(ms, me, "net.minecraftforge.fml.common.FMLCommonHandler.instance().exitJava($argText, false)")
                }
            }
            // Owned Minecraft client methods: getInstance -> getMinecraft, getMainRenderTarget -> getFramebuffer, getWindow().getWidth/Height -> displayWidth/Height
            if (mc.nameAsString == "getInstance" && mc.arguments.isEmpty() && scope != null) {
                val s = scope.toString()
                if ((hasMinecraftImport && s == "Minecraft") || s == "net.minecraft.client.Minecraft") {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "getMinecraft")
                }
            }
            if (mc.nameAsString == "getMainRenderTarget" && mc.arguments.isEmpty() && isMinecraftScopeExpr(scope)) {
                val (ns, ne) = bounds(mc.name)
                addEdit(ns, ne, "getFramebuffer")
            }
            if (mc.nameAsString == "bindWrite" && mc.arguments.size == 1 && scope != null) {
                val isOwnedFb = (scope is NameExpr && receiverType(scope) == "net.minecraft.client.shader.Framebuffer") ||
                    (scope is MethodCallExpr && scope.nameAsString == "getMainRenderTarget" &&
                        scope.arguments.isEmpty() && isMinecraftScopeExpr(scope.scope.orElse(null)))
                if (isOwnedFb) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "bindFramebuffer")
                }
            }
            if (mc.nameAsString in setOf("getWidth", "getHeight") && mc.arguments.isEmpty() &&
                scope is MethodCallExpr && scope.nameAsString == "getWindow" && scope.arguments.isEmpty()
            ) {
                val winOwner = scope.scope.orElse(null)
                if (winOwner is NameExpr && receiverType(winOwner) == "net.minecraft.client.Minecraft") {
                    val (ws, _) = bounds(scope.name)
                    val (_, ce) = bounds(mc)
                    val targetField = if (mc.nameAsString == "getWidth") "displayWidth" else "displayHeight"
                    addEdit(ws, ce, targetField)
                }
            }
            // Owned ShaderGroup.process(f) -> render(f), resize(w, h) -> createBindFramebuffers(w, h)
            if (scope is NameExpr && receiverType(scope) == "net.minecraft.client.shader.ShaderGroup") {
                if (mc.nameAsString == "process" && mc.arguments.size == 1) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "render")
                } else if (mc.nameAsString == "resize" && mc.arguments.size == 2) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "createBindFramebuffers")
                }
            }
            // ServerLifecycleHooks.getCurrentServer() -> FMLCommonHandler.instance().getMinecraftServerInstance()
            if (mc.nameAsString == "getCurrentServer" && mc.arguments.isEmpty() && scope != null) {
                val s = scope.toString()
                if ((hasServerLifecycleHooks && s == "ServerLifecycleHooks") ||
                    s == "net.minecraftforge.fml.server.ServerLifecycleHooks"
                ) {
                    val (cs, ce) = bounds(mc)
                    addEdit(cs, ce, "FMLCommonHandler.instance().getMinecraftServerInstance()")
                    extraImports += "net.minecraftforge.fml.common.FMLCommonHandler"
                    removeImport("net.minecraftforge.fml.server.ServerLifecycleHooks")
                }
            }
            // player.sendMessage(component, Util.DUMMY_UUID) -> player.sendMessage(component)
            if (mc.nameAsString == "sendMessage" && mc.arguments.size == 2) {
                val second = mc.getArgument(1).toString()
                if ((hasUtilImport && second == "Util.DUMMY_UUID") || second == "net.minecraft.util.Util.DUMMY_UUID") {
                    val (_, a0e) = bounds(mc.getArgument(0))
                    val (_, a1e) = bounds(mc.getArgument(1))
                    addEdit(a0e, a1e, "")
                    if (hasUtilImport && unit.findAll(FieldAccessExpr::class.java).all {
                            it.scope.toString() != "Util" || it.nameAsString == "DUMMY_UUID"
                        }
                    ) {
                        removeImport("net.minecraft.util.Util")
                    }
                }
            }
        }

        // Owned enum field rewrites & qualified renamed MC/Forge class scopes (e.g. net.minecraft.potion.Effects.REGENERATION)
        // plus restoring native Forge 1.12.2 FML types wrapped in forward-route ModporterLegacy shims.
        val hasDist = isOwned("Dist", "net.minecraftforge.api.distmarker.Dist")
        val hasActionResult = isOwned("ActionResultType", "net.minecraft.util.ActionResultType")
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (isInsideRemovedDeferredField(fa, localDeferred)) continue
            val full = fa.toString()
            val sc = fa.scope.toString()
            if (generatedMember(full, "ModporterLegacyWorldCompat", "FMLLog")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.fml.common.FMLLog")
                continue
            }
            if (generatedMember(full, "ModporterLegacyWorldCompat", "ReflectionHelper")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.fml.relauncher.ReflectionHelper")
                continue
            }
            if (generatedMember(full, "ModporterLegacyWorldCompat", "OreDictionary")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.oredict.OreDictionary")
                continue
            }
            if (generatedMember(full, "ModporterLegacyWorldCompat", "InitMapGenEvent")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.event.terraingen.InitMapGenEvent")
                continue
            }
            if (generatedMember(full, "ModporterLegacyLwjgl", "Keyboard")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "org.lwjgl.input.Keyboard")
                continue
            }
            if ((generatedMember(sc, "ModporterLegacyBlockEnums", "BlockLogEnumAxis")) &&
                fa.nameAsString in setOf("X", "Y", "Z", "NONE")
            ) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraft.block.BlockLog.EnumAxis.${fa.nameAsString}")
                continue
            }
            if (fa.nameAsString == "AXIS" &&
                (sc == "net.minecraft.block.RotatedPillarBlock" || (hasRotatedPillarImport && sc == "RotatedPillarBlock"))
            ) {
                val pMc = fa.parentNode.orElse(null) as? MethodCallExpr
                val pairedWithLogAxis = when {
                    pMc != null && pMc.nameAsString in setOf("with", "withProperty") && pMc.arguments.size == 2 &&
                        pMc.getArgument(0) === fa && generatedAxis(pMc.getArgument(1)) -> true
                    pMc != null && pMc.nameAsString == "get" && pMc.arguments.size == 1 && pMc.getArgument(0) === fa -> {
                        val gpMc = pMc.parentNode.orElse(null) as? MethodCallExpr
                        gpMc != null && gpMc.nameAsString == "equals" && gpMc.arguments.size == 1 &&
                            generatedAxis(gpMc.getArgument(0))
                    }
                    else -> false
                }
                if (pairedWithLogAxis) {
                    loweredLogAxisNodes += fa
                    val (fs, fe) = bounds(fa)
                    addEdit(fs, fe, "net.minecraft.block.BlockLog.LOG_AXIS")
                    continue
                }
            }
            if (generatedMember(full, "ModporterLegacyLoader", "Loader")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.fml.common.Loader")
                continue
            }
            if ((generatedMember(full, "ModporterLegacyConfiguration", "CATEGORY_GENERAL")) ||
                (generatedMember(full, "ModporterLegacyConfiguration", "CATEGORY_CLIENT"))
            ) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.common.config.Configuration.${fa.nameAsString}")
                continue
            }
            if (generatedMember(full, "ModporterLegacyConfiguration", "ConfigManager")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.common.config.ConfigManager")
                continue
            }
            if (generatedMember(full, "ModporterLegacyConfiguration", "Config")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "net.minecraftforge.common.config.Config")
                continue
            }
            val qualifiedTarget = classRenames[full]
            if (qualifiedTarget != null) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, qualifiedTarget)
                continue
            }
            if (hasDist && sc == "Dist" && fa.nameAsString == "DEDICATED_SERVER") {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "Side.SERVER")
            } else if (hasActionResult && sc == "ActionResultType" && fa.nameAsString == "CONSUME") {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, "EnumActionResult.SUCCESS")
            } else if (fa.nameAsString == "TABS" && ((hasItemGroupImport && sc == "ItemGroup") || sc == "net.minecraft.item.ItemGroup")) {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, "CREATIVE_TAB_ARRAY")
            } else if (fa.scope is NameExpr && receiverType(fa.scope as NameExpr) in entityTypes && fa.nameAsString == "level") {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, "world")
            } else if (fa.scope is NameExpr && receiverType(fa.scope as NameExpr) in livingTypes &&
                fa.nameAsString in setOf("goalSelector", "targetSelector")
            ) {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, if (fa.nameAsString == "goalSelector") "tasks" else "targetTasks")
            } else if (fa.nameAsString == "abilities" && fa.scope is NameExpr && receiverType(fa.scope as NameExpr) == "net.minecraft.entity.player.PlayerEntity") {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, "capabilities")
            } else if ((sc == "Blocks" && isOwned("Blocks", "net.minecraft.block.Blocks")) || sc == "net.minecraft.block.Blocks") {
                // LOG and LOG2 denote families. Only restore the forward pair in a proven
                // legacy pre-init helper, never collapse a native species selector.
                val mapped = when (fa.nameAsString) {
                    "GRASS_BLOCK" -> "GRASS"
                    "OAK_LOG", "ACACIA_LOG" -> {
                        val enclosing = fa.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val array = fa.findAncestor(com.github.javaparser.ast.expr.ArrayInitializerExpr::class.java).orElse(null)
                        val constructors = array?.values?.filterIsInstance<ObjectCreationExpr>().orEmpty()
                        val pair = constructors.map { it.arguments.singleOrNull()?.toString() }
                        require(enclosing in provenPreInitHelperMethods && array?.values?.size == 2 &&
                            pair == listOf("$sc.OAK_LOG", "$sc.ACACIA_LOG") &&
                            constructors.map { it.type.nameWithScope }.distinct().size == 1
                        ) { "Ambiguous flattened log species cannot be restored as a legacy block family" }
                        if (fa.nameAsString == "OAK_LOG") "LOG" else "LOG2"
                    }
                    else -> null
                }
                if (mapped != null) {
                    val (ns, ne) = bounds(fa.name)
                    addEdit(ns, ne, mapped)
                }
            } else if ((hasBiomesImport && sc == "Biomes") || sc == "net.minecraft.world.biome.Biomes") {
                val mappedBiome = when (fa.nameAsString) {
                    "SWAMP" -> "SWAMPLAND"
                    "SNOWY_TUNDRA" -> "ICE_PLAINS"
                    "SNOWY_TAIGA" -> "COLD_TAIGA"
                    else -> null
                }
                if (mappedBiome != null) {
                    val (ns, ne) = bounds(fa.name)
                    addEdit(ns, ne, mappedBiome)
                }
            } else if (fa.nameAsString == "HORIZONTAL_FACING" &&
                ((hasHorizontalBlockImport && sc == "HorizontalBlock") || sc == "net.minecraft.block.HorizontalBlock")
            ) {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, "FACING")
            } else if (fa.nameAsString == "GUI_ICONS_LOCATION" &&
                ((hasAbstractGuiImport && sc == "AbstractGui") || sc == "net.minecraft.client.gui.AbstractGui")
            ) {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, "ICONS")
            } else if (fa.scope is NameExpr && receiverType(fa.scope as NameExpr) in entityTypes &&
                fa.nameAsString in setOf("yRot", "xRot", "yRotO", "xRotO")
            ) {
                val mappedRot = when (fa.nameAsString) {
                    "yRot" -> "rotationYaw"
                    "xRot" -> "rotationPitch"
                    "yRotO" -> "prevRotationYaw"
                    else -> "prevRotationPitch"
                }
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, mappedRot)
            } else if (fa.scope is NameExpr && receiverType(fa.scope as NameExpr) in worldTypes && fa.nameAsString == "isClientSide") {
                val (ns, ne) = bounds(fa.name)
                addEdit(ns, ne, "isRemote")
            } else if (fa.nameAsString == "EMPTY" && ((hasStyleImport && sc == "Style") || sc == "net.minecraft.util.text.Style")) {
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, if (hasStyleImport && sc == "Style") "new Style()" else "new net.minecraft.util.text.Style()")
            } else if (fa.nameAsString in setOf("x", "y", "z") &&
                fa.scope is MethodCallExpr &&
                (fa.scope as MethodCallExpr).nameAsString == "getMotion" &&
                (fa.scope as MethodCallExpr).arguments.isEmpty() &&
                isOwnedEntityScopeExpr((fa.scope as MethodCallExpr).scope.orElse(null))
            ) {
                val motCall = fa.scope as MethodCallExpr
                val (ns, _) = bounds(motCall.name)
                val (_, fe) = bounds(fa)
                addEdit(ns, fe, "motion${fa.nameAsString.uppercase(java.util.Locale.ROOT)}")
            }
        }

        // Restore native Forge 1.12.2 FML/Config annotations & types wrapped in ModporterLegacyLoader/Configuration
        val hasUnsupportedLegacyConfigNested = Regex("""\bModporterLegacyConfiguration\.FieldWrapper\b""")
            .containsMatchIn(source)
        if (!hasUnsupportedLegacyConfigNested) {
            for (ann in unit.findAll(AnnotationExpr::class.java)) {
                val annName = ann.nameAsString
                val m = Regex("""^(?:[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.Config(\.[A-Za-z0-9_.]+)?$""")
                    .matchEntire(annName)
                if (m != null && isGeneratedBridge(annName.substringBefore(".Config"), "ModporterLegacyConfiguration")) {
                    val (ns, ne) = bounds(ann.name)
                    addEdit(ns, ne, "net.minecraftforge.common.config.Config${m.groupValues[1]}")
                }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (isInsideRemovedDeferredField(cit, localDeferred)) continue
            if (cit.parentNode.orElse(null) is ClassOrInterfaceType) continue
            val full = cit.nameWithScope
            val cfgChanged = Regex("""^(?:[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.ConfigChangedEvent(\.[A-Za-z0-9_.]+)?$""").matchEntire(full)
            val cfgAnn = Regex("""^(?:[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.Config(\.[A-Za-z0-9_.]+)?$""").matchEntire(full)
            val cfgProp = Regex("""^(?:[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.Property(\.[A-Za-z0-9_.]+)?$""").matchEntire(full)
            val initMapGen = Regex("""^(?:[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.InitMapGenEvent(\.[A-Za-z0-9_.]+)?$""").matchEntire(full)
            when {
                generatedMember(full, "ModporterLegacyLoader", "FMLFingerprintViolationEvent") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent")
                }
                generatedMember(full, "ModporterLegacyLoader", "FMLConstructionEvent") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.common.event.FMLConstructionEvent")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "FMLLog") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.common.FMLLog")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "ReflectionHelper") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.relauncher.ReflectionHelper")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "ShapelessOreRecipe") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.oredict.ShapelessOreRecipe")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "ShapedOreRecipe") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.oredict.ShapedOreRecipe")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "BlockDirt") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.block.BlockDirt")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "BlockTorch") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.block.BlockTorch")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "OreDictionary") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.oredict.OreDictionary")
                }
                generatedMember(full, "ModporterLegacyLwjgl", "Keyboard") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "org.lwjgl.input.Keyboard")
                }
                initMapGen != null && isGeneratedBridge(full.substringBefore(".InitMapGenEvent"), "ModporterLegacyWorldCompat") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.event.terraingen.InitMapGenEvent${initMapGen.groupValues[1]}")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "MapGenBase") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.world.gen.MapGenBase")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "MapGenMineshaft") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.world.gen.structure.MapGenMineshaft")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "MapGenNetherBridge") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.world.gen.structure.MapGenNetherBridge")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "MapGenStronghold") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.world.gen.structure.MapGenStronghold")
                }
                generatedMember(full, "ModporterLegacyWorldCompat", "MapGenVillage") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraft.world.gen.structure.MapGenVillage")
                }
                generatedMember(full, "ModporterLegacyLoader", "Loader") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.common.Loader")
                }
                generatedMember(full, "ModporterLegacyLoader", "ModMetadata") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.common.ModMetadata")
                }
                !hasUnsupportedLegacyConfigNested && cfgChanged != null && isGeneratedBridge(full.substringBefore(".ConfigChangedEvent"), "ModporterLegacyConfiguration") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.fml.client.event.ConfigChangedEvent${cfgChanged.groupValues[1]}")
                }
                !hasUnsupportedLegacyConfigNested && cfgAnn != null && isGeneratedBridge(full.substringBefore(".Config"), "ModporterLegacyConfiguration") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.common.config.Config${cfgAnn.groupValues[1]}")
                }
                !hasUnsupportedLegacyConfigNested &&
                    (generatedMember(full, "ModporterLegacyConfiguration", "ConfigManager")) -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.common.config.ConfigManager")
                }
                !hasUnsupportedLegacyConfigNested && cfgProp != null && isGeneratedBridge(full.substringBefore(".Property"), "ModporterLegacyConfiguration") -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.common.config.Property${cfgProp.groupValues[1]}")
                }
                !hasUnsupportedLegacyConfigNested &&
                    (generatedMember(full, "ModporterLegacyConfiguration", "ConfigCategory")) -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.common.config.ConfigCategory")
                }
                !hasUnsupportedLegacyConfigNested &&
                    (isGeneratedBridge(full, "ModporterLegacyConfiguration")) -> {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, "net.minecraftforge.common.config.Configuration")
                }
            }
        }
        if (hasMatrixStackImport || "com.mojang.blaze3d.matrix.MatrixStack" in source) {
            val badMatrixUse = unit.findAll(ClassOrInterfaceType::class.java).any { cit ->
                val full = cit.nameWithScope
                val isMs = full == "com.mojang.blaze3d.matrix.MatrixStack" || (hasMatrixStackImport && full == "MatrixStack")
                isMs && loweredMatrixStackNodes.none { isDescendantOf(cit, it) }
            }
            if (badMatrixUse) {
                throw IllegalArgumentException(
                    "1.15+ Blaze3D MatrixStack outside supported FontRenderer.drawString(new MatrixStack(), ...) has no Forge 1.12.2 equivalent"
                )
            }
            if (hasMatrixStackImport) removeImport("com.mojang.blaze3d.matrix.MatrixStack")
        }
        if (!hasUnsupportedLegacyConfigNested) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && isGeneratedBridge(imp.nameAsString, "ModporterLegacyConfiguration")) {
                    removeImport(imp.nameAsString)
                }
            }
        }
        if (hasLootParamsImport || "net.minecraft.loot.LootParameters" in source) {
            val badLpFa = unit.findAll(FieldAccessExpr::class.java).any { fa ->
                val sc = fa.scope.toString()
                (sc == "net.minecraft.loot.LootParameters" || (hasLootParamsImport && sc == "LootParameters")) &&
                    loweredLootParamNodes.none { isDescendantOf(fa, it) }
            }
            val badLpCit = unit.findAll(ClassOrInterfaceType::class.java).any { cit ->
                (cit.nameWithScope == "net.minecraft.loot.LootParameters" || (hasLootParamsImport && cit.nameAsString == "LootParameters")) &&
                    loweredLootParamNodes.none { isDescendantOf(cit, it) }
            }
            val badLpName = hasLootParamsImport && unit.findAll(NameExpr::class.java).any { ne ->
                ne.nameAsString == "LootParameters" && loweredLootParamNodes.none { isDescendantOf(ne, it) }
            }
            if (badLpFa || badLpCit || badLpName) {
                throw IllegalArgumentException("Unsupported 1.16.5 LootParameters reference has no lossless automatic Forge 1.12.2 LootContext.Builder equivalent")
            }
            if (hasLootParamsImport) removeImport("net.minecraft.loot.LootParameters")
        }
        if (hasRotatedPillarImport && loweredLogAxisNodes.isNotEmpty()) {
            val residualRp = unit.findAll(NameExpr::class.java).any { ne ->
                ne.nameAsString == "RotatedPillarBlock" && loweredLogAxisNodes.none { isDescendantOf(ne, it) }
            } || unit.findAll(ClassOrInterfaceType::class.java).any { cit ->
                cit.nameAsString == "RotatedPillarBlock" && loweredLogAxisNodes.none { isDescendantOf(cit, it) }
            }
            if (!residualRp) removeImport("net.minecraft.block.RotatedPillarBlock")
        }
        if (deadShimSimpleNames.isNotEmpty()) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in generatedBridgeTypes) {
                    removeImport(imp.nameAsString)
                }
            }
        }

        // 6b. Forge 1.12.2 SideTransformer strips client classes (e.g. FontRenderer) on Dedicated Server.
        // Annotate @SubscribeEvent methods taking owned net.minecraftforge.client.event.* parameters with
        // @SideOnly(Side.CLIENT) when neither the method nor its enclosing class is already client-only.
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.parameters.size != 1) continue
            val hasOwnedSubscribeEvent = m.annotations.any { ann ->
                val nm = ann.nameAsString
                nm == "net.minecraftforge.eventbus.api.SubscribeEvent" ||
                    nm == "net.minecraftforge.fml.common.eventhandler.SubscribeEvent" ||
                    (nm == "SubscribeEvent" && importsBySimple["SubscribeEvent"] in setOf(
                        "net.minecraftforge.eventbus.api.SubscribeEvent",
                        "net.minecraftforge.fml.common.eventhandler.SubscribeEvent",
                    ))
            }
            if (!hasOwnedSubscribeEvent) continue
            val hasMethodSideOnly = m.annotations.any { ann ->
                ann.nameAsString in setOf(
                    "SideOnly",
                    "net.minecraftforge.fml.relauncher.SideOnly",
                    "OnlyIn",
                    "net.minecraftforge.api.distmarker.OnlyIn",
                )
            }
            if (hasMethodSideOnly) continue
            val enclosingCls = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val clsAlreadyClientOnly = enclosingCls?.annotations?.any { ann ->
                val nm = ann.nameAsString
                val txt = ann.toString()
                nm in setOf(
                    "SideOnly",
                    "net.minecraftforge.fml.relauncher.SideOnly",
                    "OnlyIn",
                    "net.minecraftforge.api.distmarker.OnlyIn",
                ) || ((nm == "EventBusSubscriber" || nm.endsWith(".EventBusSubscriber")) &&
                    ("Dist.CLIENT" in txt || "Side.CLIENT" in txt))
            } == true
            if (clsAlreadyClientOnly) continue

            val pType = m.parameters[0].typeAsString
            val pFqn = when {
                pType.startsWith("net.minecraftforge.client.event.") -> pType
                '.' in pType -> {
                    val head = pType.substringBefore('.')
                    val imp = importsBySimple[head]
                    if (imp != null) "$imp.${pType.substringAfter('.')}" else null
                }
                else -> importsBySimple[pType]
            }
            if (pFqn == null || !pFqn.startsWith("net.minecraftforge.client.event.")) continue

            val firstAnn = m.annotations.minByOrNull { bounds(it).first } ?: continue
            val (annStart, _) = bounds(firstAnn)
            var lineStart = annStart
            while (lineStart > 0 && source[lineStart - 1] != '\n') lineStart--
            val prefixOnLine = source.substring(lineStart, annStart)
            val insertPos = if (prefixOnLine.isNotEmpty() && prefixOnLine.all { it == ' ' || it == '\t' }) lineStart else annStart
            val indent = if (insertPos == lineStart) prefixOnLine else ""
            addEdit(
                insertPos,
                insertPos,
                "$indent@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)\n",
            )
        }

        // Pre-check whether outer-imported `PlayerEvent` only references FML gameevent sub-events so its import can be pruned
        if (importsBySimple["PlayerEvent"] == "net.minecraftforge.event.entity.player.PlayerEvent") {
            val outerPlayerCits = unit.findAll(ClassOrInterfaceType::class.java).filter { cit ->
                if (isInsideRemovedDeferredField(cit, localDeferred)) return@filter false
                val parent = cit.parentNode.orElse(null)
                if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === cit) return@filter false
                cit.nameWithScope == "PlayerEvent" || cit.nameWithScope.startsWith("PlayerEvent.")
            }
            val outerPlayerNameRefs = unit.findAll(NameExpr::class.java).filter { ne ->
                !isInsideRemovedDeferredField(ne, localDeferred) && ne.nameAsString == "PlayerEvent"
            }
            val allRewrittenToFml = outerPlayerCits.isNotEmpty() &&
                outerPlayerNameRefs.isEmpty() &&
                outerPlayerCits.all { cit ->
                    val rest = cit.nameWithScope.removePrefix("PlayerEvent.")
                    cit.nameWithScope.startsWith("PlayerEvent.") && rest in fmlGamePlayerEventSimpleNames
                }
            if (allRewrittenToFml) {
                removeImport("net.minecraftforge.event.entity.player.PlayerEvent")
            }
        }

        // 8. Injective class & import renames (strictly ownership-checked + deduplicated!)
        val renamedSimpleMap = linkedMapOf<String, String>()
        val seenFinalImports = mutableSetOf<String>()
        for (imp in unit.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            val fqn = imp.nameAsString
            if (fqn in removedImports) {
                var (is_, ie) = bounds(imp)
                if (ie < source.length && source[ie] == '\r') ie++
                if (ie < source.length && source[ie] == '\n') ie++
                addEdit(is_, ie, "")
                continue
            }
            val targetFqn = resolveImportRename(fqn)
            if (targetFqn != null) {
                val oldSimple = fqn.substringAfterLast('.')
                val newSimple = targetFqn.substringAfterLast('.')
                if (oldSimple != newSimple) {
                    renamedSimpleMap[oldSimple] = newSimple
                }
                if (!seenFinalImports.add(targetFqn)) {
                    var (is_, ie) = bounds(imp)
                    if (ie < source.length && source[ie] == '\r') ie++
                    if (ie < source.length && source[ie] == '\n') ie++
                    addEdit(is_, ie, "")
                } else {
                    val (ns, ne) = bounds(imp.name)
                    addEdit(ns, ne, targetFqn)
                }
            } else if (fqn == "net.minecraft.block.AbstractBlock") {
                // Remove AbstractBlock import once Properties calls have been lowered
                var (is_, ie) = bounds(imp)
                if (ie < source.length && source[ie] == '\r') ie++
                if (ie < source.length && source[ie] == '\n') ie++
                addEdit(is_, ie, "")
            } else if (!seenFinalImports.add(fqn)) {
                var (is_, ie) = bounds(imp)
                if (ie < source.length && source[ie] == '\r') ie++
                if (ie < source.length && source[ie] == '\n') ie++
                addEdit(is_, ie, "")
            }
        }

        // Rewrite owned FQN, outer-imported scoped types, and simple type references in AST (`ClassOrInterfaceType` + static `NameExpr` scopes)
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (isInsideRemovedDeferredField(cit, localDeferred)) continue
            if (cit.scope.isPresent) {
                val full = cit.nameWithScope
                val leading = full.substringBefore('.')
                val resolvedFull = importsBySimple[leading]?.let { "$it.${full.substringAfter('.')}" } ?: full
                val targetFqn = resolveImportRename(resolvedFull)
                if (targetFqn != null) {
                    val (cs, ce) = bounds(cit)
                    addEdit(cs, ce, targetFqn)
                }
                continue
            }
            val newSimple = renamedSimpleMap[cit.nameAsString] ?: continue
            val (ns, ne) = bounds(cit.name)
            addEdit(ns, ne, newSimple)
        }
        if (renamedSimpleMap.isNotEmpty()) {
            for (ne in unit.findAll(NameExpr::class.java)) {
                if (isInsideRemovedDeferredField(ne, localDeferred)) continue
                val newSimple = renamedSimpleMap[ne.nameAsString] ?: continue
                val parent = ne.parentNode.orElse(null)
                // Only rename NameExpr when it acts as a type/enum qualifier (`Direction.NORTH`, `Blocks.STONE`, `ActionResultType.SUCCESS`)
                val isTypeQualifier = (parent is FieldAccessExpr && parent.scope === ne) ||
                    (parent is MethodCallExpr && parent.scope.orElse(null) === ne)
                if (isTypeQualifier) {
                    val (ns, neEnd) = bounds(ne)
                    addEdit(ns, neEnd, newSimple)
                }
            }
        }

        // Add any newly required imports (deduplicated against existing & renamed imports)
        val existingTargetImports = unit.imports.mapNotNull { imp ->
            if (imp.isStatic || imp.isAsterisk) null
            else if (imp.nameAsString in removedImports) null
            else classRenames[imp.nameAsString] ?: imp.nameAsString
        }.toSet()
        val importsToInsert = extraImports.filter { it !in existingTargetImports }.sorted()
        if (importsToInsert.isNotEmpty()) {
            val insertPos = when {
                unit.packageDeclaration.isPresent -> bounds(unit.packageDeclaration.get()).second
                else -> 0
            }
            val prefix = if (insertPos > 0) "\n" else ""
            val suffix = if (insertPos == 0) "\n" else ""
            val block = prefix + importsToInsert.joinToString("\n") { "import $it;" } + suffix
            addEdit(insertPos, insertPos, block)
        }

        return applyNonOverlappingEdits(source, edits)
    }

    private fun isShadowedByLocalOrParam(node: Node, name: String): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (val curNode = cur) {
                is LambdaExpr -> if (curNode.parameters.any { it.nameAsString == name }) return true
                is MethodDeclaration -> {
                    if (curNode.parameters.any { it.nameAsString == name }) return true
                    val body = curNode.body.orElse(null)
                    val methodCls = curNode.findAncestor(ClassOrInterfaceDeclaration::class.java)
                    if (body != null && body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            .any { it.nameAsString == name && it.findAncestor(ClassOrInterfaceDeclaration::class.java) == methodCls }
                    ) return true
                    return false
                }
                is com.github.javaparser.ast.body.ConstructorDeclaration -> {
                    if (curNode.parameters.any { it.nameAsString == name }) return true
                    if (curNode.body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                            .any { it.nameAsString == name }
                    ) return true
                    return false
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isInsideRemovedDeferredField(node: Node, localDeferred: List<DeferredFieldInfo>): Boolean {
        if (localDeferred.isEmpty()) return false
        val fieldNames = localDeferred.map { it.fieldName }.toSet()
        var cur: Node? = node
        while (cur != null) {
            if (cur is FieldDeclaration) {
                val v = cur.variables.singleOrNull()
                if (v != null && (v.nameAsString in fieldNames || v.typeAsString.startsWith("DeferredRegister<"))) {
                    return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun renameSimpleTypeIfOwned(simple: String, importsBySimple: Map<String, String>): String {
        val fqn = importsBySimple[simple] ?: return simple
        val mapped = classRenames[fqn] ?: return simple
        return mapped.substringAfterLast('.')
    }

    private fun isBlockPropertiesCreationText(argText: String): Boolean =
        "AbstractBlock.Properties.create(" in argText ||
            "Block.Properties.create(" in argText ||
            "AbstractBlock.Properties.of(" in argText ||
            "Block.Properties.of(" in argText

    private fun lowerBlockOrItemCreationText(
        exprText: String,
        importsBySimple: Map<String, String>,
        extraImports: MutableSet<String>,
    ): String {
        val parsed = parser.parseExpression<Expression>(exprText).result.orElseThrow {
            IllegalArgumentException("Cannot parse creation expression: $exprText")
        }
        if (parsed !is ObjectCreationExpr) return exprText
        val typeName = parsed.type.nameAsString
        if (typeName == "Block" && parsed.arguments.size == 1 &&
            isBlockPropertiesCreationText(parsed.getArgument(0).toString())
        ) {
            val (mat, setters) = parseBlockPropertiesChain(parsed.getArgument(0))
            val needsSubclass = setters.any { it.startsWith("setSoundType(") }
            return if (!needsSubclass) {
                buildString {
                    append("new Block($mat)")
                    for (s in setters) append(".$s")
                }
            } else {
                buildString {
                    append("new Block($mat) { { ")
                    for (s in setters) append("this.$s; ")
                    append("} }")
                }
            }
        }
        if (typeName == "Item" && parsed.arguments.size == 1 &&
            parsed.getArgument(0).toString().startsWith("new Item.Properties()")
        ) {
            val setters = parseItemPropertiesChain(parsed.getArgument(0))
            return buildString {
                append("new Item()")
                for (s in setters) append(".$s")
            }
        }
        if (typeName == "BlockItem" && parsed.arguments.size == 2 &&
            parsed.getArgument(1).toString().startsWith("new Item.Properties()")
        ) {
            val setters = parseItemPropertiesChain(parsed.getArgument(1))
            val rawBlockArg = parsed.getArgument(0).toString().removeSuffix(".get()")
            extraImports += "net.minecraft.item.ItemBlock"
            return buildString {
                append("new ItemBlock($rawBlockArg)")
                for (s in setters) append(".$s")
            }
        }
        val mappedType = renameSimpleTypeIfOwned(typeName, importsBySimple)
        return if (mappedType != typeName) exprText.replaceFirst("new $typeName(", "new $mappedType(") else exprText
    }

    private fun parseBlockPropertiesChain(expr: Expression): Pair<String, List<String>> {
        val calls = mutableListOf<MethodCallExpr>()
        var cur: Expression = expr
        while (cur is MethodCallExpr) {
            calls += cur
            val next = cur.scope.orElse(null) ?: break
            if (cur.nameAsString == "create" || cur.nameAsString == "of") break
            cur = next
        }
        calls.reverse()
        val createCall = calls.firstOrNull { it.nameAsString == "create" || it.nameAsString == "of" }
            ?: throw IllegalArgumentException("Block properties chain must start with Properties.create/of(Material...): $expr")
        require(createCall.arguments.size in 1..2) {
            "Unsupported Properties.${createCall.nameAsString}(...) arity: $createCall"
        }
        val materialArg = createCall.getArgument(0).toString()
            .replace("Material.EARTH", "Material.GROUND")
            .replace("Material.ORGANIC", "Material.GRASS")
        val setters = mutableListOf<String>()
        for (call in calls.drop(1)) {
            when (call.nameAsString) {
                "hardnessAndResistance", "strength" -> {
                    when (call.arguments.size) {
                        1 -> {
                            val h = call.getArgument(0).toString()
                            setters += "setHardness($h)"
                            setters += "setResistance($h)"
                        }
                        2 -> {
                            setters += "setHardness(${call.getArgument(0)})"
                            setters += "setResistance(${call.getArgument(1)})"
                        }
                        else -> throw IllegalArgumentException("Unsupported ${call.nameAsString} arity: $call")
                    }
                }
                "zeroHardnessAndResistance" -> {
                    setters += "setHardness(0.0F)"
                    setters += "setResistance(0.0F)"
                }
                "sound" -> {
                    require(call.arguments.size == 1) { "Unsupported sound(...) arity: $call" }
                    setters += "setSoundType(${call.getArgument(0)})"
                }
                "setLightLevel" -> {
                    require(call.arguments.size == 1) { "Unsupported setLightLevel(...) arity: $call" }
                    val lam = call.getArgument(0) as? LambdaExpr
                        ?: throw IllegalArgumentException("setLightLevel requires constant lambda (s -> N): $call")
                    val bodyStr = lam.body.toString().trim().removeSuffix(";")
                    val lvl = bodyStr.toIntOrNull()
                        ?: throw IllegalArgumentException("Dynamic setLightLevel lambda '$lam' has no static Forge 1.12.2 equivalent")
                    require(lvl in 0..15) { "Light level out of range [0, 15]: $lvl" }
                    setters += "setLightLevel(${lvl} / 15.0F)"
                }
                else -> throw IllegalArgumentException(
                    "Unsupported AbstractBlock.Properties method '${call.nameAsString}' for Forge 1.12.2 backport"
                )
            }
        }
        return materialArg to setters
    }

    private fun parseItemPropertiesChain(expr: Expression): List<String> {
        val calls = mutableListOf<MethodCallExpr>()
        var cur: Expression = expr
        while (cur is MethodCallExpr) {
            calls += cur
            cur = cur.scope.orElse(null)
                ?: throw IllegalArgumentException("Malformed Item.Properties chain: $expr")
        }
        require(cur is ObjectCreationExpr && cur.typeAsString.endsWith("Item.Properties")) {
            "Expected new Item.Properties() base expression, got: $cur"
        }
        calls.reverse()
        val setters = mutableListOf<String>()
        for (call in calls) {
            when (call.nameAsString) {
                "maxStackSize", "stacksTo" -> {
                    require(call.arguments.size == 1)
                    setters += "setMaxStackSize(${call.getArgument(0)})"
                }
                "maxDamage", "defaultMaxDamage", "durability" -> {
                    require(call.arguments.size == 1)
                    setters += "setMaxDamage(${call.getArgument(0)})"
                }
                "group", "tab" -> {
                    require(call.arguments.size == 1)
                    val gArg = call.getArgument(0).toString().replace("ItemGroup.", "CreativeTabs.")
                    setters += "setCreativeTab($gArg)"
                }
                else -> throw IllegalArgumentException(
                    "Unsupported Item.Properties method '${call.nameAsString}' for Forge 1.12.2 backport"
                )
            }
        }
        return setters
    }

    private fun isFmlGamePlayerEventType(t: String, importsBySimple: Map<String, String>): Boolean {
        val simple = t.substringAfterLast('.')
        if (simple !in fmlGamePlayerEventSimpleNames) return false
        if (t.startsWith("net.minecraftforge.event.entity.player.PlayerEvent.") ||
            t.startsWith("net.minecraftforge.fml.common.gameevent.PlayerEvent.")
        ) return true
        if ('.' !in t) {
            val imp = importsBySimple[t] ?: return false
            return imp == "net.minecraftforge.event.entity.player.PlayerEvent.$t" ||
                imp == "net.minecraftforge.fml.common.gameevent.PlayerEvent.$t"
        }
        if (t.startsWith("PlayerEvent.")) {
            val imp = importsBySimple["PlayerEvent"] ?: return false
            return imp == "net.minecraftforge.event.entity.player.PlayerEvent" ||
                imp == "net.minecraftforge.fml.common.gameevent.PlayerEvent"
        }
        return false
    }

    private fun isEntityPlayerEventType(t: String, importsBySimple: Map<String, String>): Boolean {
        if (isFmlGamePlayerEventType(t, importsBySimple)) return false
        if (t.startsWith("net.minecraftforge.event.entity.player.PlayerInteractEvent") ||
            t.startsWith("net.minecraftforge.event.entity.player.PlayerEvent")
        ) return true
        if (t.startsWith("PlayerEvent.") &&
            importsBySimple["PlayerEvent"] == "net.minecraftforge.event.entity.player.PlayerEvent"
        ) return true
        for ((simple, ownerFqn) in playerEventOwnedTypes) {
            val rootSimple = simple.substringBefore('.')
            val fullTarget = if ('.' in simple) "$ownerFqn.${simple.substringAfter('.')}" else ownerFqn
            if (t == fullTarget || (t == simple && importsBySimple[rootSimple] == ownerFqn)) return true
        }
        return false
    }

    // Walk from the use to its declaration. Only preceding declarations in the
    // same block are visible. Do not search a sibling block or another class.
    private fun resolveVarTypeInEnclosingScope(node: Node, varName: String): String? {
        fun declared(expr: Expression?): String? =
            (expr as? VariableDeclarationExpr)?.variables?.firstOrNull { it.nameAsString == varName }?.typeAsString

        var child = node
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return null
            when (parent) {
                is BlockStmt -> {
                    val preceding = parent.statements.takeWhile { it !== child }
                    for (stmt in preceding.asReversed()) {
                        declared((stmt as? ExpressionStmt)?.expression)?.let { return it }
                    }
                }
                is VariableDeclarationExpr -> parent.variables.takeWhile { it !== child }
                    .firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                is ForEachStmt -> if (child === parent.body) declared(parent.variable)?.let { return it }
                is ForStmt -> parent.initialization.takeWhile { it !== child }
                    .firstNotNullOfOrNull(::declared)?.let { return it }
                is TryStmt -> if (child === parent.tryBlock || parent.resources.any { it === child }) {
                    parent.resources.takeWhile { it !== child }.firstNotNullOfOrNull(::declared)?.let { return it }
                }
                is CatchClause -> if (parent.parameter.nameAsString == varName) return parent.parameter.typeAsString
                is LambdaExpr -> parent.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                is CallableDeclaration<*> -> parent.parameters.firstOrNull { it.nameAsString == varName }?.let {
                    return if (it.isVarArgs) it.typeAsString + "[]" else it.typeAsString
                }
                is TypeDeclaration<*> -> return parent.fields.flatMap { it.variables }
                    .singleOrNull { it.nameAsString == varName }?.typeAsString
                is ObjectCreationExpr -> if (parent.anonymousClassBody.orElse(null)?.any { it === child } == true) {
                    return parent.anonymousClassBody.get().filterIsInstance<FieldDeclaration>().flatMap { it.variables }
                        .singleOrNull { it.nameAsString == varName }?.typeAsString
                }
            }
            child = parent
        }
    }

    private fun computeLineStarts(src: String): IntArray {
        val list = mutableListOf(0)
        for (i in src.indices) {
            if (src[i] == '\n') list += i + 1
        }
        return list.toIntArray()
    }

    private fun applyNonOverlappingEdits(source: String, edits: List<OffsetEdit>): String {
        if (edits.isEmpty()) return source
        // Sort by start ascending, then longer span first; drop inner edits strictly enclosed by an outer rewrite
        val ordered = edits.sortedWith(compareBy<OffsetEdit> { it.start }
            .thenBy { it.start != it.end }.thenByDescending { it.end })
        val kept = mutableListOf<OffsetEdit>()
        for (ed in ordered) {
            val prev = kept.lastOrNull()
            val isZeroWidthBoundary = prev != null && ed.start == ed.end && (ed.start == prev.end || ed.start == prev.start)
            if (prev != null && !isZeroWidthBoundary && ed.start >= prev.start && ed.end <= prev.end) {
                continue
            }
            if (prev != null && ed.start < prev.end) {
                throw IllegalArgumentException("Overlapping AST edits detected at offsets [${prev.start}..${prev.end}) and [${ed.start}..${ed.end})")
            }
            kept += ed
        }
        val out = StringBuilder(source.length + 256)
        var cursor = 0
        for (ed in kept) {
            out.append(source, cursor, ed.start)
            out.append(ed.replacement)
            cursor = ed.end
        }
        out.append(source, cursor, source.length)
        return out.toString()
    }

    private fun resolveImportRename(fqn: String): String? {
        classRenames[fqn]?.let { return it }
        val lastDot = fqn.lastIndexOf('.')
        if (lastDot > 0) {
            val outer = fqn.substring(0, lastDot)
            val inner = fqn.substring(lastDot + 1)
            classRenames[outer]?.let { return "$it.$inner" }
        }
        return null
    }

    private fun isSideEffectFreeExpr(expr: Expression): Boolean = when (expr) {
        is NameExpr -> true
        is com.github.javaparser.ast.expr.ThisExpr -> true
        is FieldAccessExpr -> isSideEffectFreeExpr(expr.scope)
        else -> false
    }

    private fun extractForwardLifecycleTryBlock(body: BlockStmt): BlockStmt? {
        val task = body.statements.filterIsInstance<ExpressionStmt>()
            .mapNotNull { it.expression as? VariableDeclarationExpr }.flatMap { it.variables }
            .filter { it.nameAsString == "modporterLifecycleTask" }
        if (task.isEmpty()) return null
        val event = (body.parentNode.orElse(null) as? MethodDeclaration)?.parameters?.singleOrNull()?.nameAsString
        val phase = provenForwardPhase(body)?.removePrefix("FML")?.removeSuffix("Event")?.uppercase()
        val guarded = body.findAll(TryStmt::class.java).singleOrNull { stmt ->
            stmt.catchClauses.any { it.parameter.nameAsString == "modporterLifecycleErr" }
        }
        require(task.size == 1 && event != null && phase != null && guarded != null) {
            "Missing or ambiguous forward lifecycle wrapper"
        }
        // The user try block is the only variable subtree. Compare dispatch,
        // phase, handler and (for the current generator) the full state cleanup.
        val container = "final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();"
        val dispatch = "if ($event != null) { $event.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }"
        val compact = """{
            $container
            Runnable modporterLifecycleTask = () -> {
                System.setProperty("modporter.1165.loaderState", "$phase");
                try {} catch (Throwable modporterLifecycleErr) { throw new RuntimeException(modporterLifecycleErr); }
            };
            $dispatch
        }"""
        val current = """{
            $container
            final Object modporterActiveExt = net.minecraftforge.fml.ModLoadingContext.get().extension();
            Runnable modporterLifecycleTask = () -> {
                String modporterPrevLoaderState = System.getProperty("modporter.1165.loaderState");
                net.minecraftforge.fml.ModContainer modporterPrevContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();
                Object modporterPrevExt = net.minecraftforge.fml.ModLoadingContext.get().extension();
                System.setProperty("modporter.1165.loaderState", "$phase");
                boolean modporterSwitchedContainer = modporterActiveContainer != null && modporterActiveContainer != modporterPrevContainer;
                if (modporterSwitchedContainer) {
                    net.minecraftforge.fml.ModLoadingContext.get().setActiveContainer(modporterActiveContainer, modporterActiveExt);
                }
                try {
                    try {} catch (Throwable modporterLifecycleErr) {
                        org.apache.logging.log4j.LogManager.getLogger().error("Modporter lifecycle phase $phase failed", modporterLifecycleErr);
                        if (modporterLifecycleErr instanceof RuntimeException) throw (RuntimeException) modporterLifecycleErr;
                        if (modporterLifecycleErr instanceof Error) throw (Error) modporterLifecycleErr;
                        throw new RuntimeException(modporterLifecycleErr);
                    }
                } finally {
                    if (modporterSwitchedContainer) {
                        net.minecraftforge.fml.ModLoadingContext.get().setActiveContainer(modporterPrevContainer, modporterPrevExt);
                    }
                    if (modporterPrevLoaderState != null) {
                        System.setProperty("modporter.1165.loaderState", modporterPrevLoaderState);
                    } else {
                        System.clearProperty("modporter.1165.loaderState");
                    }
                }
            };
            $dispatch
        }"""
        val expected = parser.parseBlock(if (body.statements.size == 3) compact else current).result.orElseThrow()
        expected.findAll(TryStmt::class.java).single { it.catchClauses.isNotEmpty() }.tryBlock = guarded.tryBlock.clone()
        require(body == expected) { "Modified forward lifecycle wrapper cannot be removed safely" }
        return guarded.tryBlock
    }

    private fun provenForwardPhase(body: BlockStmt): String? {
        val marker = body.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "setProperty" && it.scope.map { sc -> sc.toString() == "System" }.orElse(false) &&
                it.arguments.size == 2 && it.getArgument(0).toString() == "\"modporter.1165.loaderState\"" &&
                it.getArgument(1) is StringLiteralExpr
        } ?: return null
        return when ((marker.getArgument(1) as StringLiteralExpr).asString()) {
            "PREINITIALIZATION" -> "FMLPreInitializationEvent"
            "INITIALIZATION" -> "FMLInitializationEvent"
            "POSTINITIALIZATION" -> "FMLPostInitializationEvent"
            else -> null
        }
    }

    private fun extractForwardLifecycleEventSimple(body: BlockStmt): String =
        requireNotNull(provenForwardPhase(body)) { "Missing or ambiguous forward lifecycle phase" }

    private fun collectProvenProxyLifecyclePhases(
        parsed: Map<Path, Pair<String, CompilationUnit>>,
    ): Map<Pair<String, String>, String> {
        data class ClsInfo(
            val fqn: String,
            val unit: CompilationUnit,
            val decl: ClassOrInterfaceDeclaration,
            val importsBySimple: Map<String, String>,
        )
        val classesByFqn = linkedMapOf<String, ClsInfo>()
        val subclassesBySuper = linkedMapOf<String, MutableList<String>>()
        for ((_, pair) in parsed) {
            val (_, cu) = pair
            val imps = linkedMapOf<String, String>()
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk) {
                    imps[imp.nameAsString.substringAfterLast('.')] = imp.nameAsString
                }
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = cls.fullyQualifiedName.orElse(null) ?: continue
                require(fqn !in classesByFqn) { "Duplicate Java class '$fqn' has ambiguous lifecycle ownership" }
                classesByFqn[fqn] = ClsInfo(fqn, cu, cls, imps)
            }
        }
        fun resolveTypeFqn(info: ClsInfo, rawType: String): String? {
            val clean = rawType.substringBefore('<').trim()
            if (clean in classesByFqn) return clean
            val nested = info.fqn + "." + clean
            if (nested in classesByFqn) return nested
            info.importsBySimple[clean]?.let { return it.takeIf(classesByFqn::containsKey) }
            val pkg = info.unit.packageDeclaration.map { it.nameAsString }.orElse("")
            if (pkg.isNotEmpty()) {
                val samePkg = "$pkg.$clean"
                if (samePkg in classesByFqn) return samePkg
            }
            return null
        }
        for (info in classesByFqn.values) {
            for (ext in info.decl.extendedTypes) {
                val supFqn = resolveTypeFqn(info, ext.nameWithScope) ?: continue
                subclassesBySuper.getOrPut(supFqn) { mutableListOf() }.add(info.fqn)
            }
        }

        val result = linkedMapOf<Pair<String, String>, String>()
        val queue = ArrayDeque<Triple<ClsInfo, MethodDeclaration, String>>()
        val visited = mutableSetOf<Triple<String, String, String>>()

        val propagated = mutableSetOf<Triple<String, String, String>>()
        fun recordPhase(targetFqn: String, methodName: String, phase: String) {
            if (!propagated.add(Triple(targetFqn, methodName, phase))) return
            val key = targetFqn to methodName
            val prev = result[key]
            if (prev == null) {
                result[key] = phase
            } else if (prev != phase) {
                result[key] = "CONFLICT"
            }
            val tInfo = classesByFqn[targetFqn] ?: return
            for (tm in tInfo.decl.methods) {
                if (tm.nameAsString != methodName || tm.parameters.size != 1) continue
                val pt = tm.getParameter(0).typeAsString
                if ((pt == "FMLCommonSetupEvent" && tInfo.importsBySimple[pt] == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent") ||
                    pt == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent"
                ) {
                    if (visited.add(Triple(targetFqn, methodName, phase))) {
                        queue.addLast(Triple(tInfo, tm, phase))
                    }
                }
            }
            for (subFqn in subclassesBySuper[targetFqn].orEmpty()) {
                recordPhase(subFqn, methodName, phase)
            }
        }

        // The forward wrapper can lose a legacy clientSideOnly marker. A common handler
        // cannot eagerly link a physical client class on the 1.12.2 dedicated server.
        fun owns(info: ClsInfo, name: String, fqn: String): Boolean =
            name == fqn || (name == fqn.substringAfterLast('.') && info.importsBySimple[name] == fqn)

        // Follow eager field/initializer/constructor evaluation, including
        // delegated constructors and local factories. A lambda or a nested
        // declaration is not itself executed by constructing the handler.
        fun requiresClientAtConstruction(info: ClsInfo, arity: Int): Boolean {
            val seen = identityNodeSet()
            class Construction {
                private val visitedConstructors = mutableSetOf<Pair<String, Int>>()

                fun construct(target: ClsInfo, count: Int): Boolean {
                    if (!visitedConstructors.add(target.fqn to count)) return false
                    val cls = target.decl
                    if (cls.fields.any { field -> field.variables.any { v ->
                        v.initializer.orElse(null)?.let { eager(target, it) } == true
                    } }) return true
                    if (cls.members.filterIsInstance<InitializerDeclaration>().any { eager(target, it.body) }) return true
                    val ctors = cls.constructors.filter { it.parameters.size == count || it.parameters.any { p -> p.isVarArgs } }
                    if (ctors.any { eager(target, it.body) }) return true
                    return cls.extendedTypes.any { type ->
                        val sup = resolveTypeFqn(target, type.nameWithScope)?.let(classesByFqn::get) ?: return@any false
                        val delegated = ctors.flatMap { it.body.statements.filterIsInstance<ExplicitConstructorInvocationStmt>() }
                        val explicit = delegated.filterNot { it.isThis }.map { it.arguments.size }
                        val implicit = ctors.isEmpty() || delegated.size < ctors.size
                        (implicit && construct(sup, 0)) || explicit.any { construct(sup, it) }
                    }
                }

                private fun eager(owner: ClsInfo, node: Node): Boolean {
                    if (!seen.add(node) || node is LambdaExpr || node is TypeDeclaration<*>) return false
                    when (node) {
                        is MethodCallExpr -> {
                            val scope = node.scope.orElse(null)
                            if (node.nameAsString in setOf("getInstance", "getMinecraft") && node.arguments.isEmpty() &&
                                owns(owner, scope?.toString().orEmpty(), "net.minecraft.client.Minecraft")
                            ) return true
                            if (scope == null || scope is com.github.javaparser.ast.expr.ThisExpr ||
                                scope.toString() == owner.decl.nameAsString
                            ) {
                                if (owner.decl.methods.any { method ->
                                    method.nameAsString == node.nameAsString && method.parameters.size == node.arguments.size &&
                                        method.body.orElse(null)?.let { eager(owner, it) } == true
                                }) return true
                            }
                        }
                        is ExplicitConstructorInvocationStmt -> if (node.isThis && construct(owner, node.arguments.size)) return true
                        is ObjectCreationExpr -> {
                            val target = resolveTypeFqn(owner, node.type.nameWithScope)?.let(classesByFqn::get)
                            if (target != null && construct(target, node.arguments.size)) return true
                        }
                    }
                    return node.childNodes.any { eager(owner, it) }
                }
            }
            return Construction().construct(info, arity)
        }

        fun validateCommonSetup(info: ClsInfo, method: MethodDeclaration, body: BlockStmt) {
            fun refuse(reason: String): Nothing = throw IllegalArgumentException(
                "Unguarded $reason in common setup " + info.fqn + "." + method.nameAsString +
                    " has no proven physical client boundary for Forge 1.12.2"
            )
            // A block, arbitrary conditional, or logical world side is not a
            // physical-side boundary. Only client setup emits a proven guard.
            for (call in body.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null) ?: continue
                if (call.nameAsString == "registerKeyBinding" && call.arguments.size == 1 &&
                    owns(info, scope.toString(), "net.minecraftforge.fml.client.registry.ClientRegistry")
                ) refuse("client key binding registration")
                if (call.nameAsString in setOf("getInstance", "getMinecraft") && call.arguments.isEmpty() &&
                    owns(info, scope.toString(), "net.minecraft.client.Minecraft")
                ) refuse("eager Minecraft client initialization")
            }
            for (ctor in body.findAll(ObjectCreationExpr::class.java)) {
                val fqn = resolveTypeFqn(info, ctor.type.nameWithScope) ?: continue
                if (requiresClientAtConstruction(classesByFqn.getValue(fqn), ctor.arguments.size)) {
                    refuse("eager Minecraft client initialization in '$fqn'")
                }
            }
        }

        // Seed from unwrapped @Mod lifecycle methods
        for (info in classesByFqn.values) {
            val hasModImp = info.importsBySimple["Mod"] == "net.minecraftforge.fml.common.Mod"
            val isMod = info.decl.annotations.any {
                it.nameAsString == "net.minecraftforge.fml.common.Mod" || (hasModImp && it.nameAsString == "Mod")
            }
            if (!isMod) continue
            for (m in info.decl.methods) {
                val p0 = m.parameters.singleOrNull() ?: continue
                val pt = p0.typeAsString
                if (pt != "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent" &&
                    !(pt == "FMLCommonSetupEvent" && info.importsBySimple[pt] == "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent")
                ) continue
                val body = m.body.orElse(null) ?: continue
                val unwrapped = extractForwardLifecycleTryBlock(body)
                validateCommonSetup(info, m, unwrapped ?: body)
                if (unwrapped == null) continue
                val phase = provenForwardPhase(body) ?: continue
                if (visited.add(Triple(info.fqn, m.nameAsString, phase))) {
                    queue.addLast(Triple(info, m, phase))
                }
            }
        }

        while (queue.isNotEmpty()) {
            val (info, method, phase) = queue.removeFirst()
            val pName = method.parameters.singleOrNull()?.nameAsString ?: continue
            val body = method.body.orElse(null) ?: continue
            val searchNode = extractForwardLifecycleTryBlock(body) ?: body
            validateCommonSetup(info, method, searchNode)
            val fieldTypes = linkedMapOf<String, String>()
            for (f in info.decl.fields) {
                for (v in f.variables) {
                    resolveTypeFqn(info, v.typeAsString)?.let { fieldTypes[v.nameAsString] = it }
                }
            }
            for (mc in searchNode.findAll(MethodCallExpr::class.java)) {
                if (mc.arguments.size != 1) continue
                val a0 = mc.getArgument(0) as? NameExpr ?: continue
                if (a0.nameAsString != pName) continue
                val sc = mc.scope.orElse(null)
                val targetFqn = when {
                    sc == null || sc is com.github.javaparser.ast.expr.ThisExpr -> info.fqn
                    sc is com.github.javaparser.ast.expr.SuperExpr -> info.decl.extendedTypes.firstOrNull()?.let { resolveTypeFqn(info, it.nameWithScope) }
                    sc is NameExpr && !isShadowedByLocalOrParam(mc, sc.nameAsString) -> fieldTypes[sc.nameAsString]
                    sc is FieldAccessExpr && sc.scope is com.github.javaparser.ast.expr.ThisExpr -> fieldTypes[sc.nameAsString]
                    else -> null
                } ?: continue
                if (targetFqn == info.fqn && mc.nameAsString == method.nameAsString) continue
                recordPhase(targetFqn, mc.nameAsString, phase)
            }
        }
        return result
    }

    private fun identityNodeSet(): MutableSet<Node> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    private fun escapeJavaString(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
}

// Conservative preflight for the access transformer and Java passes only.
// The output is never emitted. Reparse the rewritten Java before pruning.
internal fun stripNativeRestorableShimRefs(source: String): String {
    var out = source
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyLoader\.FMLFingerprintViolationEvent\b"""), "net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyLoader\.FMLConstructionEvent\b"""), "net.minecraftforge.fml.common.event.FMLConstructionEvent")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyLoader\.Loader\b"""), "net.minecraftforge.fml.common.Loader")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyLoader\.ModMetadata\b"""), "net.minecraftforge.fml.common.ModMetadata")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.FMLLog\b"""), "net.minecraftforge.fml.common.FMLLog")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.ReflectionHelper\b"""), "net.minecraftforge.fml.relauncher.ReflectionHelper")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.OreDictionary\b"""), "net.minecraftforge.oredict.OreDictionary")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyLwjgl\.Keyboard\b"""), "org.lwjgl.input.Keyboard")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.InitMapGenEvent\b"""), "net.minecraftforge.event.terraingen.InitMapGenEvent")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.MapGenBase\b"""), "net.minecraft.world.gen.MapGenBase")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.MapGenMineshaft\b"""), "net.minecraft.world.gen.structure.MapGenMineshaft")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.MapGenNetherBridge\b"""), "net.minecraft.world.gen.structure.MapGenNetherBridge")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.MapGenStronghold\b"""), "net.minecraft.world.gen.structure.MapGenStronghold")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.MapGenVillage\b"""), "net.minecraft.world.gen.structure.MapGenVillage")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.ShapelessOreRecipe\b"""), "net.minecraftforge.oredict.ShapelessOreRecipe")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.ShapedOreRecipe\b"""), "net.minecraftforge.oredict.ShapedOreRecipe")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.BlockDirt\b"""), "net.minecraft.block.BlockDirt")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.BlockTorch\b"""), "net.minecraft.block.BlockTorch")
        .replace(Regex("""\.build\s*\(\s*(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.LEGACY_LOOT_PARAMETER_SET\s*\)"""), ".build()")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterModBusRegistrations\.(?:setCreativeTab|noopTranslationKey|setItemMaxStackSize|setItemMaxDamage)\s*\("""), "(")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterModBusRegistrations\.getMutableBiomeSpawnList\s*\(([A-Za-z0-9_.]+),\s*"""), "$1.getSpawnableList(")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterModBusRegistrations\.getEntityKey\s*\("""), "net.minecraft.entity.EntityList.getKey(")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyResourceLocations\.of\s*\("""), "new net.minecraft.util.ResourceLocation(")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyModels\.setCustomModelResourceLocation\s*\("""), "net.minecraftforge.client.model.ModelLoader.setCustomModelResourceLocation(")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyRegistries\.blocks\s*\(\s*\)"""), "net.minecraft.block.Block.REGISTRY")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyRegistries\.items\s*\(\s*\)"""), "net.minecraft.item.Item.REGISTRY")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyRegistries\.biomes\s*\(\s*\)"""), "net.minecraft.world.biome.Biome.REGISTRY")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyRegistries\.enchantments\s*\(\s*\)"""), "net.minecraft.enchantment.Enchantment.REGISTRY")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyRegistries\.potions\s*\(\s*\)"""), "net.minecraft.potion.Potion.REGISTRY")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyRegistries\.sounds\s*\(\s*\)"""), "net.minecraft.util.SoundEvent.REGISTRY")
        .replace(Regex("""\(\s*(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyBlockEnums\.BlockLogEnumAxis\.(X|Y|Z|NONE)\s*\)\.toAxis\s*\(\s*\)"""), "net.minecraft.block.BlockLog.EnumAxis.$1")
        .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyBlockEnums\.BlockLogEnumAxis\.(X|Y|Z|NONE)\b"""), "net.minecraft.block.BlockLog.EnumAxis.$1")
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getItemByNameOrId\s*\("""),
            "net.minecraft.item.Item.getByNameOrId(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getSpawnEggEntityId\s*\("""),
            "net.minecraft.item.ItemMonsterPlacer.getNamedIdFrom(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getTaskEntries\s*\(([A-Za-z0-9_.]+)\)"""),
            "$1.taskEntries",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.isBiome\s*\("""),
            "(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.worldProvider\s*\(([A-Za-z0-9_.]+)\)\.getBiome\s*\("""),
            "$1.getBiome(",
        )
        .replace(
            Regex("""if\s*\(\s*!(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.enterItemSetDamage\s*\([A-Za-z0-9_.]+\.class\s*,\s*[A-Za-z0-9_]+\s*\)\s*\)\s*\{\s*super\.setDamage\([^;{}]+\);\s*return;\s*\}"""),
            "",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.exitItemSetDamage\s*\([A-Za-z0-9_.]+\.class\s*,\s*[A-Za-z0-9_]+\s*\)\s*;"""),
            "",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.spawnEntity\s*\(([A-Za-z0-9_.]+),\s*"""),
            "$1.spawnEntity(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.displayGUIChest\s*\(([A-Za-z0-9_.]+),\s*"""),
            "$1.displayGUIChest(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getEventPlayer\s*\(([A-Za-z0-9_.]+)\)"""),
            "$1.getPlayer()",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getEventHand\s*\(([A-Za-z0-9_.]+)\)"""),
            "$1.getHand()",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getLootTableManager\s*\(([A-Za-z0-9_.]+)\)"""),
            "$1.getLootTableManager()",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.growBlock\s*\((\(*\s*(?:\([A-Za-z0-9_.]+\)\s*)?[A-Za-z0-9_.]+\s*\)*),\s*"""),
            "$1.grow(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getBlockDrops\s*\(([A-Za-z0-9_.]+),\s*"""),
            "$1.getDrops(",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.collectBlockDrops\s*\(((?:[^;{},()]|\([^;{}()]*\))+),\s*([A-Za-z0-9_.]+),\s*"""),
            "$2.getDrops($1, ",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.asStringTooltipList\s*\(((?:[^;{},()]|\([^;{}()]*\))+)\)"""),
            "$1",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getLoadedEntities\s*\(([A-Za-z0-9_.]+)\)"""),
            "$1.loadedEntityList",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.dimensionId\s*\(([A-Za-z_][A-Za-z0-9_]*)\)"""),
            "$1.dimension",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getServerWorld\s*\(([A-Za-z0-9_.]+),\s*((?:[^;{},()]|\([^;{}()]*\))+)\)"""),
            "$1.getWorld($2)",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.changeDimension\s*\(([A-Za-z0-9_.]+),\s*((?:[^;{},()]|\([^;{}()]*\))+),\s*((?:[^;{},()]|\([^;{}()]*\))+)\)"""),
            "$1.changeDimension($2, $3)",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.getChunkBiome\s*\(([^,()]+),\s*([^,()]+),\s*(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.worldProvider\s*\(([^()]+)\)\.getBiomeProvider\s*\(\s*\)\s*\)"""),
            "$1.getBiome($2, $3.getBiomeProvider())",
        )
        .replace(
            Regex("""\(?\s*\(?([A-Za-z0-9_.()]+)\)?\s*instanceof\s*(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.IEntityOwnable\s*\|\|\s*\(?\1\)?\s*instanceof\s*net\.minecraft\.entity\.passive\.TameableEntity\s*\|\|\s*\(?\1\)?\s*instanceof\s*net\.minecraft\.entity\.passive\.horse\.AbstractHorseEntity\s*\)?"""),
            "($1 instanceof net.minecraft.entity.IEntityOwnable)",
        )
        .replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyWorldCompat\.(getOwner|getOwnerId)\s*\(([^()]+)\)"""),
            "((net.minecraft.entity.IEntityOwnable) ($2)).$1()",
        )
    out = out.replace(Regex("""(?m)^\s*import\s+[a-zA-Z0-9_.]+\.(?:ModporterLegacy(?:WorldCompat|Loader|Configuration|Models|ResourceLocations|Registries|BlockEnums|Lwjgl)|ModporterModBusRegistrations)\s*;\s*$"""), "")
    if ("\"PREINITIALIZATION\"" in source) {
        out = out.replace(
            Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyLoader\.currentModMetadata\s*\(\s*\)"""),
            "event.getModMetadata()",
        )
    }
    val hasUnsupportedConfigNested = Regex("""\bModporterLegacyConfiguration\.FieldWrapper\b""")
        .containsMatchIn(out)
    if (!hasUnsupportedConfigNested) {
        out = out
            .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.ConfigChangedEvent\b"""), "net.minecraftforge.fml.client.event.ConfigChangedEvent")
            .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.ConfigManager\b"""), "net.minecraftforge.common.config.ConfigManager")
            .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.Config\b"""), "net.minecraftforge.common.config.Config")
            .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.Property\b"""), "net.minecraftforge.common.config.Property")
            .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\.ConfigCategory\b"""), "net.minecraftforge.common.config.ConfigCategory")
            .replace(Regex("""(?:\b[a-zA-Z0-9_.]+\.)?ModporterLegacyConfiguration\b"""), "net.minecraftforge.common.config.Configuration")
    }
    return out
}
