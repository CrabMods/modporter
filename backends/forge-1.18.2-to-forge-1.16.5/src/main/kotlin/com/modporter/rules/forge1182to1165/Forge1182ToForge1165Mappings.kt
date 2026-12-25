package com.modporter.rules.forge1182to1165

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/**
 * Strictly-unique reverse Forge 1.18.2 (Official Mojang) -> Forge 1.16.5 (MCP/SRG) mapping tables.
 * Ambiguous reverse rows and semantic non-drop-in classes are explicitly excluded and audited.
 */
internal class Forge1182ToForge1165Mappings private constructor(
    val classRenames: Map<String, String>,
    val fieldRenames: Map<Pair<String, String>, ReverseMember>,
    val methodRenames: Map<MethodKey, ReverseMember>,
    val methodsByOwnerName: Map<Pair<String, String>, List<Pair<String, ReverseMember>>>,
    val excludedEntries: Map<String, ExclusionRecord>,
) {
    data class ReverseMember(val mcpName: String, val srgName: String)
    data class MethodKey(val owner1182: String, val mojName: String, val desc1182: String)
    data class ExclusionRecord(val kind: String, val symbol: String, val candidates: String, val reason: String)

    val allClassRenames: Map<String, String> by lazy {
        buildMap {
            putAll(classRenames)
            putAll(FORGE_REVERSE_CLASS_MOVES)
        }
    }

    /** Check if a 1.18.2 class FQN was explicitly excluded due to ambiguity or semantic divergence. */
    fun classExclusion(fqn1182: String): ExclusionRecord? = excludedEntries[fqn1182]

    /** Check if a 1.18.2 method key was explicitly excluded due to ambiguity. */
    fun methodExclusion(owner1182: String, mojName: String, desc1182: String): ExclusionRecord? =
        excludedEntries["$owner1182#$mojName$desc1182"]

    /** Check if a 1.18.2 field/method/class is a known 1.17/1.18-only feature without a lossless 1.16.5 equivalent. */
    fun unsupportedFeatureReason(fqnOrMember: String): String? = UNSUPPORTED_117_118_FEATURES[fqnOrMember]

    /** Map a 1.18.2 Mojang class FQN to its unique 1.16.5 MCP FQN if present and verified in targetIndex. */
    fun mapClassName(fqn: String, targetIndex: Forge1182BackportSdkIndex? = null, dotInner: Boolean = false): String? {
        if (fqn in excludedEntries) return null
        val mapped = lookupClassInternal(fqn, targetIndex) ?: return null
        if (targetIndex != null && !targetIndex.hasSourceOrBinary(mapped)) return null
        return if (dotInner) mapped.replace('$', '.') else mapped
    }

    private fun lookupClassInternal(fqn: String, targetIndex: Forge1182BackportSdkIndex?): String? {
        allClassRenames[fqn]?.let { return it }
        // Handle dot-separated inner classes (e.g., Foo.Bar -> Foo$Bar)
        val dotParts = fqn.split('.')
        if (dotParts.size >= 2) {
            var split = dotParts.size - 1
            while (split >= 1) {
                val outerDots = dotParts.subList(0, split).joinToString(".")
                val innerDollar = dotParts.subList(split, dotParts.size).joinToString("$")
                val combined = "$outerDots$$innerDollar"
                if (combined in excludedEntries) return null
                allClassRenames[combined]?.let { return it }
                if (allClassRenames.containsKey(outerDots)) {
                    val mappedOuter = allClassRenames.getValue(outerDots)
                    val candidate = "$mappedOuter$$innerDollar"
                    if (targetIndex == null || targetIndex.has(candidate)) return candidate
                }
                split--
            }
        }
        val dollar = fqn.lastIndexOf('$')
        if (dollar > 0) {
            val outer = fqn.substring(0, dollar)
            val inner = fqn.substring(dollar + 1)
            val mappedOuter = lookupClassInternal(outer, targetIndex) ?: return null
            val candidate = "$mappedOuter$$inner"
            if (targetIndex == null || targetIndex.has(candidate)) return candidate
        }
        return null
    }

    /**
     * Resolve a 1.18.2 field access on [owner1182] to its unique 1.16.5 MCP name.
     * Requires both unique reverse mapping AND presence on mapped owner (or ancestor) in [targetIndex].
     */
    fun mapField(
        owner1182: String,
        mojName: String,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        if ("$owner1182#$mojName" in excludedEntries) return null
        val targetOwner = mapClassName(owner1182, targetIndex) ?: owner1182.takeIf { targetIndex.has(it) } ?: return null
        for (anc1182 in sourceIndex.ancestors(owner1182)) {
            if ("$anc1182#$mojName" in excludedEntries) return null
            val rev = fieldRenames[anc1182 to mojName]
            if (rev != null && rev.mcpName.isNotEmpty()) {
                if (targetIndex.findField(targetOwner, rev.mcpName) != null) {
                    return rev.mcpName
                }
            }
        }
        return null
    }

    /**
     * Resolve a 1.18.2 method call on [owner1182] with [mojName] and [arity] to its unique 1.16.5 MCP name.
     * Only returns a rename when:
     * 1. No ambiguous exclusion applies to that owner/method,
     * 2. All matching reverse entries for that arity agree on a single MCP name,
     * 3. The target 1.16.5 SDK confirms that method exists on the mapped owner (or ancestor) with that arity.
     */
    fun mapMethodByArity(
        owner1182: String,
        mojName: String,
        arity: Int,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
    ): String? {
        val targetOwner = mapClassName(owner1182, targetIndex) ?: owner1182.takeIf { targetIndex.has(it) } ?: return null
        val candidates = linkedSetOf<String>()
        for (anc1182 in sourceIndex.ancestors(owner1182)) {
            val entries = methodsByOwnerName[anc1182 to mojName].orEmpty()
            for ((desc, rev) in entries) {
                if (Forge1182BackportSdkIndex.descriptorArity(desc) != arity) continue
                if ("$anc1182#$mojName$desc" in excludedEntries) return null
                if (rev.mcpName.isNotEmpty()) {
                    candidates += rev.mcpName
                }
            }
            if (candidates.size > 1) return null
            if (candidates.size == 1) {
                val mcp = candidates.single()
                if (targetIndex.findMethodByArity(targetOwner, mcp, arity).isNotEmpty()) {
                    return mcp
                }
                candidates.clear()
            }
        }
        return null
    }

    companion object {
        private const val PREFIX = "/routes/forge1182to1165"
        val INSTANCE: Forge1182ToForge1165Mappings by lazy { load() }

        /** Verified, uniquely invertible Forge API class relocations from 1.18.2 -> 1.16.5. */
        internal val FORGE_REVERSE_CLASS_MOVES = mapOf(
            "net.minecraft.MethodsReturnNonnullByDefault" to "mcp.MethodsReturnNonnullByDefault",
            "net.minecraftforge.event.entity.EntityTeleportEvent" to "net.minecraftforge.event.entity.living.EntityTeleportEvent",
            "net.minecraftforge.fml.javafmlmod.AutomaticEventSubscriber" to "net.minecraftforge.fml.AutomaticEventSubscriber",
            "net.minecraftforge.internal.BrandingControl" to "net.minecraftforge.fml.BrandingControl",
            "net.minecraftforge.logging.CrashReportExtender" to "net.minecraftforge.fml.CrashReportExtender",
            "net.minecraftforge.data.loading.DatagenModLoader" to "net.minecraftforge.fml.DatagenModLoader",
            "net.minecraftforge.common.ForgeI18n" to "net.minecraftforge.fml.ForgeI18n",
            "net.minecraftforge.common.util.LogicalSidedProvider" to "net.minecraftforge.fml.LogicalSidedProvider",
            "net.minecraftforge.common.util.MavenVersionStringHelper" to "net.minecraftforge.fml.MavenVersionStringHelper",
            "net.minecraftforge.registries.RegistryObject" to "net.minecraftforge.fml.RegistryObject",
            "net.minecraftforge.internal.TextComponentMessageFormatHandler" to "net.minecraftforge.fml.TextComponentMessageFormatHandler",
            "net.minecraftforge.client.loading.ClientModLoader" to "net.minecraftforge.fml.client.ClientModLoader",
            "net.minecraftforge.client.ConfigGuiHandler" to "net.minecraftforge.fml.client.ConfigGuiHandler",
            "net.minecraftforge.client.loading.EarlyLoaderGUI" to "net.minecraftforge.fml.client.EarlyLoaderGUI",
            "net.minecraftforge.client.ExtendedServerListData" to "net.minecraftforge.fml.client.ExtendedServerListData",
            "net.minecraftforge.client.gui.GuiUtils" to "net.minecraftforge.fml.client.gui.GuiUtils",
            "net.minecraftforge.client.gui.LoadingErrorScreen" to "net.minecraftforge.fml.client.gui.screen.LoadingErrorScreen",
            "net.minecraftforge.client.gui.ModListScreen" to "net.minecraftforge.fml.client.gui.screen.ModListScreen",
            "net.minecraftforge.client.gui.widget.ExtendedButton" to "net.minecraftforge.fml.client.gui.widget.ExtendedButton",
            "net.minecraftforge.client.gui.widget.ModListWidget" to "net.minecraftforge.fml.client.gui.widget.ModListWidget",
            "net.minecraftforge.client.gui.widget.Slider" to "net.minecraftforge.fml.client.gui.widget.Slider",
            "net.minecraftforge.client.gui.widget.UnicodeGlyphButton" to "net.minecraftforge.fml.client.gui.widget.UnicodeGlyphButton",
            "net.minecraftforge.client.ClientRegistry" to "net.minecraftforge.fml.client.registry.ClientRegistry",
            "net.minecraftforge.network.PlayMessages" to "net.minecraftforge.fml.network.FMLPlayMessages",
            "net.minecraftforge.network.PlayMessages${'$'}SpawnEntity" to "net.minecraftforge.fml.network.FMLPlayMessages${'$'}SpawnEntity",
            "net.minecraftforge.network.PlayMessages${'$'}OpenContainer" to "net.minecraftforge.fml.network.FMLPlayMessages${'$'}OpenContainer",
            "net.minecraftforge.network.NetworkConstants" to "net.minecraftforge.fml.network.FMLNetworkConstants",
            "net.minecraftforge.server.ServerLifecycleHooks" to "net.minecraftforge.fml.server.ServerLifecycleHooks",
            "net.minecraftforge.fml.util.CertificateHelper" to "net.minecraftforge.fml.common.CertificateHelper",
            "net.minecraftforge.fml.util.EnhancedRuntimeException" to "net.minecraftforge.fml.common.EnhancedRuntimeException",
            "net.minecraftforge.fml.util.LoaderException" to "net.minecraftforge.fml.common.LoaderException",
            "net.minecraftforge.fml.util.LoaderExceptionModCrash" to "net.minecraftforge.fml.common.LoaderExceptionModCrash",
            "net.minecraftforge.fml.util.ObfuscationReflectionHelper" to "net.minecraftforge.fml.common.ObfuscationReflectionHelper",
            "net.minecraftforge.entity.IEntityAdditionalSpawnData" to "net.minecraftforge.fml.common.registry.IEntityAdditionalSpawnData",
            "net.minecraftforge.fml.util.thread.EffectiveSide" to "net.minecraftforge.fml.common.thread.EffectiveSide",
            "net.minecraftforge.fml.util.thread.SidedThreadGroup" to "net.minecraftforge.fml.common.thread.SidedThreadGroup",
            "net.minecraftforge.fml.util.thread.SidedThreadGroups" to "net.minecraftforge.fml.common.thread.SidedThreadGroups",
            "net.minecraftforge.forge.event.lifecycle.GatherDataEvent" to "net.minecraftforge.fml.event.lifecycle.GatherDataEvent",
            "net.minecraftforge.fml.event.IModBusEvent" to "net.minecraftforge.fml.event.lifecycle.IModBusEvent",
            "net.minecraftforge.event.server.ServerLifecycleEvent" to "net.minecraftforge.fml.event.server.ServerLifecycleEvent",
            "net.minecraftforge.event.server.ServerAboutToStartEvent" to "net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent",
            "net.minecraftforge.event.server.ServerStartingEvent" to "net.minecraftforge.fml.event.server.FMLServerStartingEvent",
            "net.minecraftforge.event.server.ServerStartedEvent" to "net.minecraftforge.fml.event.server.FMLServerStartedEvent",
            "net.minecraftforge.event.server.ServerStoppingEvent" to "net.minecraftforge.fml.event.server.FMLServerStoppingEvent",
            "net.minecraftforge.event.server.ServerStoppedEvent" to "net.minecraftforge.fml.event.server.FMLServerStoppedEvent",
            "net.minecraftforge.network.ConnectionType" to "net.minecraftforge.fml.network.ConnectionType",
            "net.minecraftforge.network.IContainerFactory" to "net.minecraftforge.fml.network.IContainerFactory",
            "net.minecraftforge.network.ICustomPacket" to "net.minecraftforge.fml.network.ICustomPacket",
            "net.minecraftforge.network.NetworkDirection" to "net.minecraftforge.fml.network.NetworkDirection",
            "net.minecraftforge.network.NetworkEvent" to "net.minecraftforge.fml.network.NetworkEvent",
            "net.minecraftforge.network.NetworkHooks" to "net.minecraftforge.fml.network.NetworkHooks",
            "net.minecraftforge.network.NetworkInitialization" to "net.minecraftforge.fml.network.NetworkInitialization",
            "net.minecraftforge.network.NetworkInstance" to "net.minecraftforge.fml.network.NetworkInstance",
            "net.minecraftforge.network.NetworkRegistry" to "net.minecraftforge.fml.network.NetworkRegistry",
            "net.minecraftforge.network.PacketDistributor" to "net.minecraftforge.fml.network.PacketDistributor",
            "net.minecraftforge.network.event.EventNetworkChannel" to "net.minecraftforge.fml.network.event.EventNetworkChannel",
            "net.minecraftforge.network.simple.IndexedMessageCodec" to "net.minecraftforge.fml.network.simple.IndexedMessageCodec",
            "net.minecraftforge.network.simple.SimpleChannel" to "net.minecraftforge.fml.network.simple.SimpleChannel",
            "net.minecraftforge.resource.DelegatingResourcePack" to "net.minecraftforge.fml.packs.DelegatingResourcePack",
            "net.minecraftforge.resource.ResourcePackLoader" to "net.minecraftforge.fml.packs.ResourcePackLoader",
            "net.minecraftforge.server.loading.ServerModLoader" to "net.minecraftforge.fml.server.ServerModLoader",
            "net.minecraftforge.network.filters.CommandTreeCleaner" to "net.minecraftforge.network.CommandTreeCleaner",
            "net.minecraftforge.network.filters.ForgeConnectionNetworkFilter" to "net.minecraftforge.network.ForgeConnectionNetworkFilter",
            "net.minecraftforge.network.filters.NetworkFilters" to "net.minecraftforge.network.NetworkFilters",
            "net.minecraftforge.network.filters.VanillaConnectionNetworkFilter" to "net.minecraftforge.network.VanillaConnectionNetworkFilter",
            "net.minecraftforge.network.filters.VanillaPacketFilter" to "net.minecraftforge.network.VanillaPacketFilter",
            "net.minecraftforge.network.filters.VanillaPacketSplitter" to "net.minecraftforge.network.VanillaPacketSplitter",
            "net.minecraftforge.server.permission.handler.DefaultPermissionHandler" to "net.minecraftforge.server.permission.DefaultPermissionHandler",
            "net.minecraftforge.server.permission.handler.IPermissionHandler" to "net.minecraftforge.server.permission.IPermissionHandler",
            "net.minecraftforge.client.event.ScreenOpenEvent" to "net.minecraftforge.client.event.GuiOpenEvent",
            "net.minecraftforge.client.event.ScreenEvent" to "net.minecraftforge.client.event.GuiScreenEvent",
            "net.minecraftforge.client.event.ContainerScreenEvent" to "net.minecraftforge.client.event.GuiContainerEvent",
            "net.minecraftforge.client.event.RenderLevelLastEvent" to "net.minecraftforge.client.event.RenderWorldLastEvent",
            "net.minecraftforge.client.event.MovementInputUpdateEvent" to "net.minecraftforge.client.event.InputUpdateEvent",
            "net.minecraftforge.client.event.FOVModifierEvent" to "net.minecraftforge.client.event.FOVUpdateEvent",
            "net.minecraftforge.client.event.EntityViewRenderEvent${'$'}FieldOfView" to "net.minecraftforge.client.event.EntityViewRenderEvent${'$'}FOVModifier",
            "net.minecraftforge.client.extensions.IForgeKeyMapping" to "net.minecraftforge.client.extensions.IForgeKeybinding",
            "net.minecraftforge.client.extensions.IForgeVertexConsumer" to "net.minecraftforge.client.extensions.IForgeVertexBuilder",
            "net.minecraftforge.client.model.ForgeModelBakery" to "net.minecraftforge.client.model.ModelLoader",
            "net.minecraftforge.common.extensions.IForgeMenuType" to "net.minecraftforge.common.extensions.IForgeContainerType",
            "net.minecraftforge.common.extensions.IForgeBlockEntity" to "net.minecraftforge.common.extensions.IForgeTileEntity",
            "net.minecraftforge.fml.event.config.ModConfigEvent" to "net.minecraftforge.fml.config.ModConfig${'$'}ModConfigEvent",
            "net.minecraftforge.fml.event.config.ModConfigEvent${'$'}Loading" to "net.minecraftforge.fml.config.ModConfig${'$'}Loading",
            "net.minecraftforge.fml.event.config.ModConfigEvent${'$'}Reloading" to "net.minecraftforge.fml.config.ModConfig${'$'}Reloading",
            "net.minecraftforge.client.event.DrawSelectionEvent" to "net.minecraftforge.client.event.DrawHighlightEvent",
            "net.minecraftforge.client.model.CompositeModelState" to "net.minecraftforge.client.model.ModelTransformComposition",
            "net.minecraftforge.common.world.MobSpawnSettingsBuilder" to "net.minecraftforge.common.world.MobSpawnInfoBuilder",
            "net.minecraftforge.network.HandshakeHandler" to "net.minecraftforge.fml.network.FMLHandshakeHandler",
            "net.minecraftforge.network.HandshakeHandler${'$'}HandshakeConsumer" to "net.minecraftforge.fml.network.FMLHandshakeHandler${'$'}HandshakeConsumer",
            "net.minecraftforge.common.world.ForgeWorldPreset" to "net.minecraftforge.common.world.ForgeWorldType",
            "net.minecraftforge.common.world.ForgeWorldPreset${'$'}IChunkGeneratorFactory" to "net.minecraftforge.common.world.ForgeWorldType${'$'}IChunkGeneratorFactory",
            "net.minecraftforge.common.world.ForgeWorldPreset${'$'}IBasicChunkGeneratorFactory" to "net.minecraftforge.common.world.ForgeWorldType${'$'}IBasicChunkGeneratorFactory",
        )

        /** 1.17/1.18-only Minecraft classes/APIs that have no lossless 1.16.5 equivalent. */
        internal val UNSUPPORTED_117_118_FEATURES = mapOf(
            "net.minecraft.world.level.block.entity.BlockEntityTicker" to "1.18.2 BlockEntityTicker functional ticker API has no drop-in 1.16.5 equivalent (ITickableTileEntity uses no-arg tick())",
            "net.minecraft.tags.TagKey" to "1.18.2 TagKey API has no lossless drop-in equivalent in 1.16.5 ITag/ITag.INamedTag",
            "net.minecraft.core.Holder" to "1.18.2 Holder<T> registry indirection does not exist in Minecraft 1.16.5",
            "net.minecraft.core.HolderSet" to "1.18.2 HolderSet<T> registry indirection does not exist in Minecraft 1.16.5",
            "net.minecraft.world.entity.animal.axolotl.Axolotl" to "Axolotl entity was added in Minecraft 1.17",
            "net.minecraft.world.entity.animal.goat.Goat" to "Goat entity was added in Minecraft 1.17",
            "net.minecraft.world.entity.GlowSquid" to "Glow Squid entity was added in Minecraft 1.17",
            "net.minecraft.world.level.block.PowderSnowBlock" to "Powder Snow was added in Minecraft 1.17",
            "net.minecraft.world.level.block.LightningRodBlock" to "Lightning Rod was added in Minecraft 1.17",
            "net.minecraft.world.level.block.PointedDripstoneBlock" to "Pointed Dripstone was added in Minecraft 1.17",
            "net.minecraft.world.level.block.SculkSensorBlock" to "Sculk Sensor was added in Minecraft 1.17",
            "net.minecraft.world.level.block.CandleBlock" to "Candles were added in Minecraft 1.17",
            "net.minecraft.world.item.SpyglassItem" to "Spyglass was added in Minecraft 1.17",
            "net.minecraft.world.item.BundleItem" to "Bundle was added in Minecraft 1.17",
            "net.minecraft.world.level.LevelHeightAccessor" to "1.17/1.18 variable/negative world height API (minBuildHeight/maxBuildHeight) does not exist in 1.16.5",
            "net.minecraftforge.common.ToolAction" to "1.18.2 ToolAction capability API cannot be losslessly inverted to 1.16.5 ToolType",
        )

        /** 1.17/1.18-only vanilla resource/block/item/entity IDs checked in data & asset JSON. */
        internal val UNSUPPORTED_117_118_RESOURCE_IDS = setOf(
            "minecraft:deepslate",
            "minecraft:cobbled_deepslate",
            "minecraft:deepslate_iron_ore",
            "minecraft:deepslate_gold_ore",
            "minecraft:deepslate_diamond_ore",
            "minecraft:deepslate_copper_ore",
            "minecraft:copper_ore",
            "minecraft:copper_ingot",
            "minecraft:copper_block",
            "minecraft:raw_iron",
            "minecraft:raw_gold",
            "minecraft:raw_copper",
            "minecraft:amethyst_shard",
            "minecraft:amethyst_block",
            "minecraft:budding_amethyst",
            "minecraft:tuff",
            "minecraft:calcite",
            "minecraft:dripstone_block",
            "minecraft:pointed_dripstone",
            "minecraft:moss_block",
            "minecraft:spore_blossom",
            "minecraft:glow_lichen",
            "minecraft:powder_snow",
            "minecraft:lightning_rod",
            "minecraft:tinted_glass",
            "minecraft:spyglass",
            "minecraft:bundle",
            "minecraft:axolotl",
            "minecraft:goat",
            "minecraft:glow_squid",
            "minecraft:sculk_sensor",
        )

        private fun readLines(resource: String, gzipped: Boolean): Sequence<String> {
            val stream = requireNotNull(Forge1182ToForge1165Mappings::class.java.getResourceAsStream("$PREFIX/$resource")) {
                "Missing mapping resource $PREFIX/$resource"
            }
            val unwrapped = if (gzipped) GZIPInputStream(stream) else stream
            return BufferedReader(InputStreamReader(unwrapped, StandardCharsets.UTF_8)).lineSequence()
        }

        private fun load(): Forge1182ToForge1165Mappings {
            val classes = HashMap<String, String>(8192)
            readLines("class-renames.tsv", gzipped = false).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 2) classes[parts[0]] = parts[1]
            }
            val fields = HashMap<Pair<String, String>, ReverseMember>(32768)
            readLines("field-renames.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 4) {
                    fields[parts[0] to parts[1]] = ReverseMember(parts[2], parts[3])
                }
            }
            val methods = HashMap<MethodKey, ReverseMember>(65536)
            val byOwnerName = HashMap<Pair<String, String>, MutableList<Pair<String, ReverseMember>>>(32768)
            readLines("method-renames.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 6) {
                    val key = MethodKey(parts[0], parts[1], parts[4])
                    val rev = ReverseMember(parts[3], parts[5])
                    methods[key] = rev
                    byOwnerName.getOrPut(parts[0] to parts[1]) { mutableListOf() } += parts[4] to rev
                }
            }
            val exclusions = HashMap<String, ExclusionRecord>(64)
            readLines("ambiguous-exclusions.tsv", gzipped = false).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 4) {
                    exclusions[parts[1]] = ExclusionRecord(parts[0], parts[1], parts[2], parts[3])
                }
            }
            return Forge1182ToForge1165Mappings(classes, fields, methods, byOwnerName, exclusions)
        }
    }
}
