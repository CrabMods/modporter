package com.modporter.rules.forge1165to1182

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/** Authoritative Forge 1.16.5 (MCP/Official) -> Forge 1.18.2 (Official/SRG) mapping tables. */
internal class Forge1165To1182Mappings private constructor(
    val mcpToOfficialClasses: Map<String, String>,
    val official1165To1182Classes: Map<String, String>,
    val forgeClassMoves: Map<String, String>,
    val fieldRenames: Map<Pair<String, String>, FieldTarget>,
    val methodRenames: Map<MethodKey, List<MethodTarget>>,
    val srg1182Fields: Map<Pair<String, String>, String>,
    val srg1182Methods: Map<Triple<String, String, String>, String>,
) {
    data class FieldTarget(val mojName: String, val srgName: String)
    data class MethodKey(val owner: String, val oldName: String, val arity: Int)
    data class MethodTarget(val mojName: String, val desc: String, val srgName: String)

    val allClassRenames: Map<String, String> by lazy {
        buildMap {
            putAll(mcpToOfficialClasses)
            putAll(official1165To1182Classes)
            putAll(forgeClassMoves)
        }
    }

    fun mapClassName(
        fqn: String,
        targetIndex: Forge1165SdkIndex? = null,
        dotInner: Boolean = false,
        catalogPrefixes: Set<String> = emptySet(),
    ): String {
        val raw = mapClassInternal(fqn, targetIndex, catalogPrefixes)
        return if (dotInner) raw.replace('$', '.') else raw
    }

    private val versionTagSuffix = Regex("""(?<=[a-zA-Z])\d+[a-z]?$""")

    private fun normalizePkgPrefix(pkg: String): String =
        pkg.split('.').joinToString(".") { it.replace(versionTagSuffix, "") }

    internal fun isCatalogPackage(fqn: String, catalogPrefixes: Set<String>): Boolean {
        if (catalogPrefixes.isEmpty()) return false
        val fqnPkg = fqn.substringBeforeLast('.', "")
        val normFqn = normalizePkgPrefix(fqn)
        val normPkg = normalizePkgPrefix(fqnPkg)
        return catalogPrefixes.any { pref ->
            fqn == pref || fqn.startsWith("$pref.") ||
                run {
                    val normPref = normalizePkgPrefix(pref)
                    normPref.isNotEmpty() && (
                        normFqn == normPref || normFqn.startsWith("$normPref.") ||
                            normPkg == normPref || normPkg.startsWith("$normPref.")
                        )
                }
        }
    }

    private fun isStandardOrJdkOrLoaderPackage(fqn: String): Boolean =
        fqn.startsWith("java.") || fqn.startsWith("javax.") ||
            fqn.startsWith("sun.") || fqn.startsWith("jdk.") ||
            fqn.startsWith("net.minecraft.") || fqn.startsWith("net.minecraftforge.") ||
            fqn.startsWith("com.mojang.") || fqn.startsWith("org.apache.") ||
            fqn.startsWith("com.google.") || fqn.startsWith("io.netty.") ||
            fqn.startsWith("it.unimi.") || fqn.startsWith("org.spongepowered.") ||
            fqn.startsWith("cpw.mods.") || fqn.startsWith("org.lwjgl.") ||
            fqn.startsWith("org.objectweb.") || fqn.startsWith("joptsimple.") ||
            fqn.startsWith("com.electronwill.")

    private fun mapClassInternal(fqn: String, targetIndex: Forge1165SdkIndex?, catalogPrefixes: Set<String> = emptySet()): String {
        allClassRenames[fqn]?.let { return it }
        val effectiveCatalogPrefixes = if (catalogPrefixes.isNotEmpty()) catalogPrefixes else targetIndex?.catalogPrefixes.orEmpty()
        val allowCatalog = !isStandardOrJdkOrLoaderPackage(fqn) && isCatalogPackage(fqn, effectiveCatalogPrefixes)
        if (targetIndex != null) {
            val dotParts = fqn.split('.')
            if (dotParts.size >= 2) {
                var split = dotParts.size - 1
                while (split >= 1) {
                    val outerDots = dotParts.subList(0, split).joinToString(".")
                    val innerDollar = dotParts.subList(split, dotParts.size).joinToString("$")
                    val combined = "$outerDots$$innerDollar"
                    allClassRenames[combined]?.let { return it }
                    if (allClassRenames.containsKey(outerDots)) {
                        val mappedOuter = allClassRenames.getValue(outerDots)
                        val candidate = "$mappedOuter$$innerDollar"
                        if (targetIndex.has(candidate)) return candidate
                        for (anc in targetIndex.ancestors(mappedOuter)) {
                            val inherited = "$anc$$innerDollar"
                            if (targetIndex.has(inherited)) return inherited
                        }
                    }
                    if (targetIndex.has(combined)) return combined
                    if (allowCatalog && dotParts[split - 1].firstOrNull()?.isUpperCase() == true) {
                        resolveCatalogClass(combined, targetIndex)?.let { return it }
                    }
                    split--
                }
            }
            if (fqn.startsWith("net.minecraft.") || fqn.startsWith("net.minecraftforge.")) {
                Forge1165SemanticRewriters.resolveMovedPackageClass(fqn, targetIndex)?.let { return it }
            }
            if (targetIndex.has(fqn)) return fqn
            val dollar = fqn.lastIndexOf('$')
            if (dollar > 0) {
                val outer = mapClassInternal(fqn.substring(0, dollar), targetIndex, effectiveCatalogPrefixes)
                val inner = fqn.substring(dollar + 1)
                val candidate = "$outer$$inner"
                if (targetIndex.has(candidate)) return candidate
                for (anc in targetIndex.ancestors(outer)) {
                    val inherited = "$anc$$inner"
                    if (targetIndex.has(inherited)) return inherited
                }
                if (allowCatalog) {
                    resolveCatalogClass(fqn, targetIndex)?.let { return it }
                }
            }
            if (allowCatalog) {
                resolveCatalogClass(fqn, targetIndex)?.let { return it }
            }
        } else {
            val dotParts = fqn.split('.')
            if (dotParts.size >= 2) {
                var split = dotParts.size - 1
                while (split >= 1) {
                    val outerDots = dotParts.subList(0, split).joinToString(".")
                    val innerDollar = dotParts.subList(split, dotParts.size).joinToString("$")
                    val combined = "$outerDots$$innerDollar"
                    allClassRenames[combined]?.let { return it }
                    if (allClassRenames.containsKey(outerDots)) {
                        return "${allClassRenames.getValue(outerDots)}$$innerDollar"
                    }
                    split--
                }
            }
            val dollar = fqn.lastIndexOf('$')
            if (dollar > 0) {
                return "${mapClassInternal(fqn.substring(0, dollar), null, effectiveCatalogPrefixes)}$${fqn.substring(dollar + 1)}"
            }
        }
        return fqn
    }

    /**
     * Bytecode-driven generic class relocation lookup for catalogued target libraries when
     * an external library changed package or 1.16->1.18 terminology (e.g. Group->Category, Tile->BlockEntity).
     */
    private fun resolveCatalogClass(fqn: String, targetIndex: Forge1165SdkIndex): String? {
        val parts = fqn.split('.')
        if (parts.size < 2) return null
        val rootPrefix = "${parts[0]}.${parts[1]}."
        val pool = targetIndex.classesUnderPrefix(rootPrefix).filterNot(::isStandardOrJdkOrLoaderPackage)
        if (pool.isEmpty() || isStandardOrJdkOrLoaderPackage(fqn)) return null

        val leafRaw = fqn.substringAfterLast('.')
        val outerSeg = if ('$' in leafRaw) leafRaw.substringBeforeLast('$') else parts.getOrNull(parts.size - 2)
        val leafName = leafRaw.substringAfterLast('$')
        if (leafName.firstOrNull()?.isUpperCase() != true) return null
        val outerIsClass = outerSeg != null && outerSeg.firstOrNull()?.isUpperCase() == true

        fun leafOf(cls: String): String = cls.substringAfterLast('.').substringAfterLast('$')
        fun outerChainOf(cls: String): String = cls.substringAfterLast('.').substringBeforeLast('$', "")

        // Tier 1: exact nested chain or unique simple leaf name inside library pool
        if (outerIsClass) {
            val mappedOuter = mapCatalogNameStem(outerSeg!!)
            val exactNested = pool.filter { cls ->
                val chain = cls.substringAfterLast('.')
                (chain == "$outerSeg$$leafName" || chain.endsWith("$$outerSeg$$leafName") ||
                    chain == "$mappedOuter$$leafName" || chain.endsWith("$$mappedOuter$$leafName"))
            }
            if (exactNested.size == 1) return exactNested.single()
        }
        val exactLeaf = pool.filter { leafOf(it) == leafName }
        if (exactLeaf.size == 1) return exactLeaf.single()

        // Tier 1b: direct inner-class rename on a surviving outer class (e.g. Outer$InitMethod -> Outer$Init)
        if ('$' in fqn) {
            val outer = fqn.substringBeforeLast('$')
            val inner = fqn.substringAfterLast('$')
            if (targetIndex.has(outer)) {
                val directInners = pool.filter { cls ->
                    cls.startsWith("$outer$") && cls.indexOf('$', outer.length + 1) < 0
                }
                val affixes = directInners.filter { cls ->
                    val cInner = cls.substringAfterLast('$')
                    (cInner.length >= 3 && (inner.startsWith(cInner) || inner.endsWith(cInner))) ||
                        (inner.length >= 3 && (cInner.startsWith(inner) || cInner.endsWith(inner)))
                }
                if (affixes.size == 1) return affixes.single()
            }
        }

        // Tier 2: generic 1.16->1.18 terminology normalization
        val normalizedLeaf = mapCatalogNameStem(leafName)
        if (normalizedLeaf != leafName) {
            if (outerIsClass) {
                val mappedOuter = mapCatalogNameStem(outerSeg!!)
                val nestedHits = pool.filter { cls ->
                    leafOf(cls) == normalizedLeaf && outerChainOf(cls).endsWith(mappedOuter)
                }
                if (nestedHits.size == 1) return nestedHits.single()
            }
            val normHits = pool.filter { leafOf(it) == normalizedLeaf }
            if (normHits.size == 1) return normHits.single()
        }

        // Tier 3: unique stem+suffix match (e.g. XxxTile -> YyyXxxBlockEntity)
        val stems = listOf(
            "TileEntity" to "BlockEntity",
            "Tile" to "BlockEntity",
            "Model" to "Model",
            "Group" to "Category",
        )
        for ((oldSuffix, newSuffix) in stems) {
            if (leafName.endsWith(oldSuffix) && leafName.length > oldSuffix.length + 3) {
                val baseStem = leafName.removeSuffix(oldSuffix).lowercase()
                val candidates = pool.filter { cls ->
                    val candidateLeaf = leafOf(cls)
                    candidateLeaf.endsWith(newSuffix) && candidateLeaf.lowercase().contains(baseStem)
                }
                if (candidates.size == 1) return candidates.single()
            }
        }

        // Tier 4: unique 1-char typo/spelling edit-distance match for evolved catalog classes (length >= 6)
        if (leafName.length >= 6) {
            val editHits = pool.filter { cls ->
                val cl = leafOf(cls)
                cl.length >= 6 && cl != leafName &&
                    (!outerIsClass || (outerSeg != null && (outerChainOf(cls).endsWith(outerSeg) || outerChainOf(cls).endsWith(mapCatalogNameStem(outerSeg))))) &&
                    (editDistanceAtMostOne(leafName, cl) || editDistanceAtMostOne(leafName.lowercase(), cl.lowercase()))
            }
            if (editHits.size == 1) return editHits.single()
        }

        // Tier 5: cross-sibling catalog relocation under same non-TLD vendor prefix
        if (parts[0] !in setOf("com", "net", "org", "io", "me", "dev", "uk", "de", "fr", "jp", "cn", "ru", "app", "gg", "xyz", "top", "cc")) {
            val siblingPool = targetIndex.catalogPrefixes
                .filter { it.startsWith("${parts[0]}.") && !it.startsWith(rootPrefix) }
                .flatMap { targetIndex.classesUnderPrefix(it) }
                .filterNot(::isStandardOrJdkOrLoaderPackage)
                .distinct()
            val siblingHits = siblingPool.filter { leafOf(it) == leafName }
            if (siblingHits.size == 1) return siblingHits.single()
        }
        return null
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                if (++edits > 1) return false
                if (a.length > b.length) i++
                else if (b.length > a.length) j++
                else { i++; j++ }
            }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    private fun mapCatalogNameStem(name: String): String {
        var out = name
        out = out.replace("TileEntity", "BlockEntity")
        if (out.endsWith("Tile") && !out.endsWith("BlockEntity")) {
            out = out.removeSuffix("Tile") + "BlockEntity"
        }
        if (out == "Group") {
            out = "Category"
        } else if (out.endsWith("Group")) {
            out = out.removeSuffix("Group") + "Category"
        }
        if ("Container" in out) {
            out = out.replace("Container", "Menu")
        }
        return out
    }

    fun mapField(targetOwner: String, oldName: String, targetIndex: Forge1165SdkIndex): FieldTarget? {
        for (anc in targetIndex.ancestors(targetOwner)) {
            fieldRenames[anc to oldName]?.let { return it }
        }
        return null
    }

    fun mapMethod(targetOwner: String, oldName: String, arity: Int, targetIndex: Forge1165SdkIndex): List<MethodTarget> {
        val results = mutableListOf<MethodTarget>()
        val seen = HashSet<Pair<String, String>>()
        for (anc in targetIndex.ancestors(targetOwner)) {
            for (m in methodRenames[MethodKey(anc, oldName, arity)].orEmpty()) {
                if (seen.add(m.mojName to m.desc)) {
                    results += m
                }
            }
        }
        if (results.isEmpty() && arity >= 1) {
            // Varargs fallback: match entries whose final descriptor parameter is an array ([L...; or [T)
            for (anc in targetIndex.ancestors(targetOwner)) {
                for (declArity in 1..arity.coerceAtMost(6)) {
                    for (m in methodRenames[MethodKey(anc, oldName, declArity)].orEmpty()) {
                        val paramsPart = m.desc.substringBefore(')')
                        val lastArray = paramsPart.lastIndexOf('[')
                        if (lastArray > 0 && seen.add(m.mojName to m.desc)) {
                            results += m
                        }
                    }
                }
            }
        }
        return results
    }

    fun findSourceMcpMethodNames(
        targetOwner: String,
        mojName: String,
        desc: String,
        targetIndex: Forge1165SdkIndex,
    ): List<String> {
        val arity = Forge1165SdkIndex.descriptorArity(desc)
        val seen = LinkedHashSet<String>()
        for (anc in targetIndex.ancestors(targetOwner)) {
            for ((key, targets) in methodRenames) {
                if (key.owner == anc && key.arity == arity && !key.oldName.startsWith("func_")) {
                    if (targets.any { it.mojName == mojName && it.desc == desc }) {
                        seen += key.oldName
                    }
                }
            }
        }
        return seen.toList()
    }

    fun srgField(mojOwner: String, mojName: String, targetIndex: Forge1165SdkIndex): String? {
        for (anc in targetIndex.ancestors(mojOwner)) {
            srg1182Fields[anc to mojName]?.let { return it }
        }
        return null
    }

    fun srgMethod(mojOwner: String, mojName: String, desc: String, targetIndex: Forge1165SdkIndex): String? {
        for (anc in targetIndex.ancestors(mojOwner)) {
            srg1182Methods[Triple(anc, mojName, desc)]?.let { return it }
        }
        return null
    }

    private val globalOldSrgMethodMap: Map<String, String> by lazy {
        val grouped = HashMap<String, MutableSet<String>>()
        for ((key, targets) in methodRenames) {
            if (!key.oldName.startsWith("func_")) continue
            for (t in targets) {
                if (t.srgName.startsWith("m_")) {
                    grouped.getOrPut(key.oldName) { hashSetOf() } += t.srgName
                }
            }
        }
        buildMap {
            for ((oldSrg, srgSet) in grouped) {
                if (srgSet.size == 1) put(oldSrg, srgSet.single())
            }
        }
    }

    private val globalOldSrgFieldMap: Map<String, String> by lazy {
        val grouped = HashMap<String, MutableSet<String>>()
        for ((key, target) in fieldRenames) {
            if (!key.second.startsWith("field_")) continue
            if (target.srgName.startsWith("f_")) {
                grouped.getOrPut(key.second) { hashSetOf() } += target.srgName
            }
        }
        buildMap {
            for ((oldSrg, srgSet) in grouped) {
                if (srgSet.size == 1) put(oldSrg, srgSet.single())
            }
        }
    }

    fun remapSrgMethod(oldSrg: String, newOwner: String? = null, arity: Int? = null, targetIndex: Forge1165SdkIndex? = null): String? {
        if (newOwner != null && targetIndex != null) {
            val arities = if (arity != null) listOf(arity) else (0..12).toList()
            val hits = arities.flatMap { ar -> mapMethod(newOwner, oldSrg, ar, targetIndex) }
                .map { it.srgName }
                .filter { it.startsWith("m_") }
                .distinct()
            if (hits.size == 1) return hits.single()
        }
        return globalOldSrgMethodMap[oldSrg]
    }

    fun remapSrgField(oldSrg: String, newOwner: String? = null, targetIndex: Forge1165SdkIndex? = null): String? {
        if (newOwner != null && targetIndex != null) {
            mapField(newOwner, oldSrg, targetIndex)?.srgName?.takeIf { it.startsWith("f_") }?.let { return it }
        }
        return globalOldSrgFieldMap[oldSrg]
    }

    fun remapJvmDescriptor(desc: String, targetIndex: Forge1165SdkIndex? = null): String =
        Regex("""L([^;]+);""").replace(desc) { m ->
            val fqn = m.groupValues[1].replace('/', '.')
            val mapped = mapClassName(fqn, targetIndex).replace('.', '/')
            "L$mapped;"
        }

    companion object {
        private const val PREFIX = "/routes/forge1165to1182"
        val INSTANCE: Forge1165To1182Mappings by lazy { load() }

        /** Verified Forge API class relocations and renames from 1.16.5 -> 1.18.2. */
        private val FORGE_CLASS_MOVES = mapOf(
            "mcp.MethodsReturnNonnullByDefault" to "net.minecraft.MethodsReturnNonnullByDefault",
            "net.minecraftforge.event.entity.living.EntityTeleportEvent" to "net.minecraftforge.event.entity.EntityTeleportEvent",
            "net.minecraftforge.fml.AutomaticEventSubscriber" to "net.minecraftforge.fml.javafmlmod.AutomaticEventSubscriber",
            "net.minecraftforge.fml.BrandingControl" to "net.minecraftforge.internal.BrandingControl",
            "net.minecraftforge.fml.CrashReportExtender" to "net.minecraftforge.logging.CrashReportExtender",
            "net.minecraftforge.fml.DatagenModLoader" to "net.minecraftforge.data.loading.DatagenModLoader",
            "net.minecraftforge.fml.ForgeI18n" to "net.minecraftforge.common.ForgeI18n",
            "net.minecraftforge.fml.LogicalSidedProvider" to "net.minecraftforge.common.util.LogicalSidedProvider",
            "net.minecraftforge.fml.MavenVersionStringHelper" to "net.minecraftforge.common.util.MavenVersionStringHelper",
            "net.minecraftforge.fml.RegistryObject" to "net.minecraftforge.registries.RegistryObject",
            "net.minecraftforge.fml.TextComponentMessageFormatHandler" to "net.minecraftforge.internal.TextComponentMessageFormatHandler",
            "net.minecraftforge.fml.client.ClientModLoader" to "net.minecraftforge.client.loading.ClientModLoader",
            "net.minecraftforge.fml.client.ConfigGuiHandler" to "net.minecraftforge.client.ConfigGuiHandler",
            "net.minecraftforge.fml.client.EarlyLoaderGUI" to "net.minecraftforge.client.loading.EarlyLoaderGUI",
            "net.minecraftforge.fml.client.ExtendedServerListData" to "net.minecraftforge.client.ExtendedServerListData",
            "net.minecraftforge.fml.client.gui.GuiUtils" to "net.minecraftforge.client.gui.GuiUtils",
            "net.minecraftforge.fml.client.gui.screen.LoadingErrorScreen" to "net.minecraftforge.client.gui.LoadingErrorScreen",
            "net.minecraftforge.fml.client.gui.screen.ModListScreen" to "net.minecraftforge.client.gui.ModListScreen",
            "net.minecraftforge.fml.client.gui.widget.ExtendedButton" to "net.minecraftforge.client.gui.widget.ExtendedButton",
            "net.minecraftforge.fml.client.gui.widget.ModListWidget" to "net.minecraftforge.client.gui.widget.ModListWidget",
            "net.minecraftforge.fml.client.gui.widget.Slider" to "net.minecraftforge.client.gui.widget.Slider",
            "net.minecraftforge.fml.client.gui.widget.UnicodeGlyphButton" to "net.minecraftforge.client.gui.widget.UnicodeGlyphButton",
            "net.minecraftforge.fml.client.registry.ClientRegistry" to "net.minecraftforge.client.ClientRegistry",
            "net.minecraftforge.fml.network.FMLPlayMessages" to "net.minecraftforge.network.PlayMessages",
            "net.minecraftforge.fml.network.FMLPlayMessages${'$'}SpawnEntity" to "net.minecraftforge.network.PlayMessages${'$'}SpawnEntity",
            "net.minecraftforge.fml.network.FMLPlayMessages${'$'}OpenContainer" to "net.minecraftforge.network.PlayMessages${'$'}OpenContainer",
            "net.minecraftforge.fml.network.FMLNetworkConstants" to "net.minecraftforge.network.NetworkConstants",
            "net.minecraftforge.fml.server.ServerLifecycleHooks" to "net.minecraftforge.server.ServerLifecycleHooks",
            "mcp.mobius.waila.api.IDataAccessor" to "mcp.mobius.waila.api.BlockAccessor",
            "mcp.mobius.waila.api.IPluginConfig" to "mcp.mobius.waila.api.config.IPluginConfig",
            "net.minecraft.world.biome.BiomeRegistry" to "net.minecraft.world.level.biome.Biomes",
            "net.minecraftforge.fml.client.registry.RenderingRegistry" to "net.minecraft.client.renderer.entity.EntityRenderers",
            "net.minecraftforge.fml.common.CertificateHelper" to "net.minecraftforge.fml.util.CertificateHelper",
            "net.minecraftforge.fml.common.EnhancedRuntimeException" to "net.minecraftforge.fml.util.EnhancedRuntimeException",
            "net.minecraftforge.fml.common.LoaderException" to "net.minecraftforge.fml.util.LoaderException",
            "net.minecraftforge.fml.common.LoaderExceptionModCrash" to "net.minecraftforge.fml.util.LoaderExceptionModCrash",
            "net.minecraftforge.fml.common.ObfuscationReflectionHelper" to "net.minecraftforge.fml.util.ObfuscationReflectionHelper",
            "net.minecraftforge.fml.common.registry.IEntityAdditionalSpawnData" to "net.minecraftforge.entity.IEntityAdditionalSpawnData",
            "net.minecraftforge.fml.common.thread.EffectiveSide" to "net.minecraftforge.fml.util.thread.EffectiveSide",
            "net.minecraftforge.fml.common.thread.SidedThreadGroup" to "net.minecraftforge.fml.util.thread.SidedThreadGroup",
            "net.minecraftforge.fml.common.thread.SidedThreadGroups" to "net.minecraftforge.fml.util.thread.SidedThreadGroups",
            "net.minecraftforge.fml.event.lifecycle.GatherDataEvent" to "net.minecraftforge.forge.event.lifecycle.GatherDataEvent",
            "net.minecraftforge.fml.event.lifecycle.IModBusEvent" to "net.minecraftforge.fml.event.IModBusEvent",
            "net.minecraftforge.fml.event.server.ServerLifecycleEvent" to "net.minecraftforge.event.server.ServerLifecycleEvent",
            "net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent" to "net.minecraftforge.event.server.ServerAboutToStartEvent",
            "net.minecraftforge.fml.event.server.FMLServerStartingEvent" to "net.minecraftforge.event.server.ServerStartingEvent",
            "net.minecraftforge.fml.event.server.FMLServerStartedEvent" to "net.minecraftforge.event.server.ServerStartedEvent",
            "net.minecraftforge.fml.event.server.FMLServerStoppingEvent" to "net.minecraftforge.event.server.ServerStoppingEvent",
            "net.minecraftforge.fml.event.server.FMLServerStoppedEvent" to "net.minecraftforge.event.server.ServerStoppedEvent",
            "net.minecraftforge.fml.network.ConnectionType" to "net.minecraftforge.network.ConnectionType",
            "net.minecraftforge.fml.network.IContainerFactory" to "net.minecraftforge.network.IContainerFactory",
            "net.minecraftforge.fml.network.ICustomPacket" to "net.minecraftforge.network.ICustomPacket",
            "net.minecraftforge.fml.network.NetworkDirection" to "net.minecraftforge.network.NetworkDirection",
            "net.minecraftforge.fml.network.NetworkEvent" to "net.minecraftforge.network.NetworkEvent",
            "net.minecraftforge.fml.network.NetworkHooks" to "net.minecraftforge.network.NetworkHooks",
            "net.minecraftforge.fml.network.NetworkInitialization" to "net.minecraftforge.network.NetworkInitialization",
            "net.minecraftforge.fml.network.NetworkInstance" to "net.minecraftforge.network.NetworkInstance",
            "net.minecraftforge.fml.network.NetworkRegistry" to "net.minecraftforge.network.NetworkRegistry",
            "net.minecraftforge.fml.network.PacketDistributor" to "net.minecraftforge.network.PacketDistributor",
            "net.minecraftforge.fml.network.event.EventNetworkChannel" to "net.minecraftforge.network.event.EventNetworkChannel",
            "net.minecraftforge.fml.network.simple.IndexedMessageCodec" to "net.minecraftforge.network.simple.IndexedMessageCodec",
            "net.minecraftforge.fml.network.simple.SimpleChannel" to "net.minecraftforge.network.simple.SimpleChannel",
            "net.minecraftforge.fml.packs.DelegatingResourcePack" to "net.minecraftforge.resource.DelegatingResourcePack",
            "net.minecraftforge.fml.packs.ResourcePackLoader" to "net.minecraftforge.resource.ResourcePackLoader",
            "net.minecraftforge.fml.server.LanguageHook" to "net.minecraftforge.server.LanguageHook",
            "net.minecraftforge.fml.server.ServerLifecycleHooks" to "net.minecraftforge.server.ServerLifecycleHooks",
            "net.minecraftforge.fml.server.ServerModLoader" to "net.minecraftforge.server.loading.ServerModLoader",
            "net.minecraftforge.network.CommandTreeCleaner" to "net.minecraftforge.network.filters.CommandTreeCleaner",
            "net.minecraftforge.network.ForgeConnectionNetworkFilter" to "net.minecraftforge.network.filters.ForgeConnectionNetworkFilter",
            "net.minecraftforge.network.NetworkFilters" to "net.minecraftforge.network.filters.NetworkFilters",
            "net.minecraftforge.network.VanillaConnectionNetworkFilter" to "net.minecraftforge.network.filters.VanillaConnectionNetworkFilter",
            "net.minecraftforge.network.VanillaPacketFilter" to "net.minecraftforge.network.filters.VanillaPacketFilter",
            "net.minecraftforge.network.VanillaPacketSplitter" to "net.minecraftforge.network.filters.VanillaPacketSplitter",
            "net.minecraftforge.server.permission.DefaultPermissionHandler" to "net.minecraftforge.server.permission.handler.DefaultPermissionHandler",
            "net.minecraftforge.server.permission.IPermissionHandler" to "net.minecraftforge.server.permission.handler.IPermissionHandler",
            "net.minecraftforge.client.event.GuiOpenEvent" to "net.minecraftforge.client.event.ScreenOpenEvent",
            "net.minecraftforge.client.event.GuiScreenEvent" to "net.minecraftforge.client.event.ScreenEvent",
            "net.minecraftforge.client.event.GuiContainerEvent" to "net.minecraftforge.client.event.ContainerScreenEvent",
            "net.minecraftforge.client.event.RenderWorldLastEvent" to "net.minecraftforge.client.event.RenderLevelLastEvent",
            "net.minecraftforge.client.event.InputUpdateEvent" to "net.minecraftforge.client.event.MovementInputUpdateEvent",
            "net.minecraftforge.client.event.FOVUpdateEvent" to "net.minecraftforge.client.event.FOVModifierEvent",
            "net.minecraftforge.client.event.EntityViewRenderEvent\$FOVModifier" to "net.minecraftforge.client.event.EntityViewRenderEvent\$FieldOfView",
            "net.minecraftforge.client.extensions.IForgeKeybinding" to "net.minecraftforge.client.extensions.IForgeKeyMapping",
            "net.minecraftforge.client.extensions.IForgeVertexBuilder" to "net.minecraftforge.client.extensions.IForgeVertexConsumer",
            "net.minecraftforge.client.model.ModelLoader" to "net.minecraftforge.client.model.ForgeModelBakery",
            "net.minecraftforge.common.extensions.IForgeContainerType" to "net.minecraftforge.common.extensions.IForgeMenuType",
            "net.minecraftforge.common.extensions.IForgeTileEntity" to "net.minecraftforge.common.extensions.IForgeBlockEntity",
            "net.minecraftforge.common.ToolType" to "net.minecraftforge.common.ToolAction",
            "net.minecraft.util.IntRange" to "net.minecraft.util.valueproviders.UniformInt",
            "net.minecraft.util.RangedInteger" to "net.minecraft.util.valueproviders.UniformInt",
            "net.minecraft.world.biome.Biome${'$'}RainType" to "net.minecraft.world.level.biome.Biome${'$'}Precipitation",
            "net.minecraft.world.level.biome.Biome${'$'}RainType" to "net.minecraft.world.level.biome.Biome${'$'}Precipitation",
            "net.minecraft.world.biome.Biome${'$'}Category" to "net.minecraft.world.level.biome.Biome${'$'}BiomeCategory",
            "net.minecraft.world.level.biome.Biome${'$'}Category" to "net.minecraft.world.level.biome.Biome${'$'}BiomeCategory",
            "net.minecraft.inventory.EquipmentSlotType${'$'}Group" to "net.minecraft.world.entity.EquipmentSlot${'$'}Type",
            "net.minecraft.world.entity.EquipmentSlot${'$'}Group" to "net.minecraft.world.entity.EquipmentSlot${'$'}Type",
            "net.minecraft.world.gen.feature.jigsaw.JigsawPattern${'$'}PlacementBehaviour" to "net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool${'$'}Projection",
            "net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool${'$'}PlacementBehaviour" to "net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool${'$'}Projection",
            "net.minecraftforge.fml.config.ModConfig\$ModConfigEvent" to "net.minecraftforge.fml.event.config.ModConfigEvent",
            "net.minecraftforge.fml.config.ModConfig\$Loading" to "net.minecraftforge.fml.event.config.ModConfigEvent\$Loading",
            "net.minecraftforge.fml.config.ModConfig\$Reloading" to "net.minecraftforge.fml.event.config.ModConfigEvent\$Reloading",
            "net.minecraft.tags.ITag" to "net.minecraft.tags.TagKey",
            "net.minecraft.tags.Tag" to "net.minecraft.tags.TagKey",
            "net.minecraft.tags.Tag\$Builder" to "net.minecraft.tags.Tag\$Builder",
            "net.minecraft.tags.Tag\$Entry" to "net.minecraft.tags.Tag\$Entry",
            "net.minecraft.tags.Tag\$ElementEntry" to "net.minecraft.tags.Tag\$ElementEntry",
            "net.minecraft.tags.Tag\$OptionalElementEntry" to "net.minecraft.tags.Tag\$OptionalElementEntry",
            "net.minecraft.tags.Tag\$OptionalTagEntry" to "net.minecraft.tags.Tag\$OptionalTagEntry",
            "net.minecraft.tags.Tag\$BuilderEntry" to "net.minecraft.tags.Tag\$BuilderEntry",
            "net.minecraft.tags.Tag\$TagEntry" to "net.minecraft.tags.Tag\$TagEntry",
            "net.minecraft.advancements.criterion.EntityPredicate\$AndPredicate" to "net.minecraft.advancements.critereon.EntityPredicate\$Composite",
            "net.minecraft.advancements.critereon.EntityPredicate\$AndPredicate" to "net.minecraft.advancements.critereon.EntityPredicate\$Composite",
            "net.minecraftforge.client.event.DrawHighlightEvent" to "net.minecraftforge.client.event.DrawSelectionEvent",
            "net.minecraftforge.fml.util.ThreeConsumer" to "org.apache.logging.log4j.util.TriConsumer",
            "net.minecraftforge.common.ForgeHooks" to "net.minecraftforge.common.ForgeHooks",
            "net.minecraft.entity.ai.controller.MovementController\$Action" to "net.minecraft.world.entity.ai.control.MoveControl\$Operation",
            "net.minecraft.world.entity.ai.control.MoveControl\$Action" to "net.minecraft.world.entity.ai.control.MoveControl\$Operation",
            "net.minecraft.pathfinding.WalkAndSwimNodeProcessor" to "net.minecraft.world.level.pathfinder.AmphibiousNodeEvaluator",
            "net.minecraft.world.level.pathfinder.WalkAndSwimNodeProcessor" to "net.minecraft.world.level.pathfinder.AmphibiousNodeEvaluator",
            "net.minecraft.entity.EntitySpawnPlacementRegistry\$PlacementType" to "net.minecraft.world.entity.SpawnPlacements\$Type",
            "net.minecraft.world.entity.SpawnPlacements\$PlacementType" to "net.minecraft.world.entity.SpawnPlacements\$Type",
            "net.minecraft.world.BossInfo\$Color" to "net.minecraft.world.BossEvent\$BossBarColor",
            "net.minecraft.world.BossEvent\$Color" to "net.minecraft.world.BossEvent\$BossBarColor",
            "net.minecraft.world.BossInfo\$Overlay" to "net.minecraft.world.BossEvent\$BossBarOverlay",
            "net.minecraft.world.BossEvent\$Overlay" to "net.minecraft.world.BossEvent\$BossBarOverlay",
            "net.minecraft.entity.monster.AbstractIllagerEntity\$ArmPose" to "net.minecraft.world.entity.monster.AbstractIllager\$IllagerArmPose",
            "net.minecraft.world.entity.monster.AbstractIllager\$ArmPose" to "net.minecraft.world.entity.monster.AbstractIllager\$IllagerArmPose",
            "net.minecraft.util.math.RayTraceContext\$FluidMode" to "net.minecraft.world.level.ClipContext\$Fluid",
            "net.minecraft.world.level.ClipContext\$FluidMode" to "net.minecraft.world.level.ClipContext\$Fluid",
            "net.minecraft.util.math.RayTraceContext\$BlockMode" to "net.minecraft.world.level.ClipContext\$Block",
            "net.minecraft.world.level.ClipContext\$BlockMode" to "net.minecraft.world.level.ClipContext\$Block",
            "net.minecraft.entity.projectile.AbstractArrowEntity\$PickupStatus" to "net.minecraft.world.entity.projectile.AbstractArrow\$Pickup",
            "net.minecraft.world.entity.projectile.AbstractArrow\$PickupStatus" to "net.minecraft.world.entity.projectile.AbstractArrow\$Pickup",
            "net.minecraft.village.PointOfInterestManager\$Status" to "net.minecraft.world.entity.ai.village.poi.PoiManager\$Occupancy",
            "net.minecraft.world.entity.ai.village.poi.PoiManager\$Status" to "net.minecraft.world.entity.ai.village.poi.PoiManager\$Occupancy",
            "net.minecraftforge.client.model.ModelTransformComposition" to "net.minecraftforge.client.model.CompositeModelState",
            "net.minecraft.loot.ConstantRange" to "net.minecraft.world.level.storage.loot.providers.number.ConstantValue",
            "net.minecraft.loot.RandomValueRange" to "net.minecraft.world.level.storage.loot.providers.number.UniformGenerator",
            "net.minecraftforge.common.world.MobSpawnInfoBuilder" to "net.minecraftforge.common.world.MobSpawnSettingsBuilder",
            "net.minecraftforge.fml.network.FMLHandshakeHandler" to "net.minecraftforge.network.HandshakeHandler",
            "net.minecraftforge.fml.network.FMLHandshakeHandler${'$'}HandshakeConsumer" to "net.minecraftforge.network.HandshakeHandler${'$'}HandshakeConsumer",
            "net.minecraftforge.common.world.ForgeWorldType" to "net.minecraftforge.common.world.ForgeWorldPreset",
            "net.minecraftforge.common.world.ForgeWorldType${'$'}IChunkGeneratorFactory" to "net.minecraftforge.common.world.ForgeWorldPreset${'$'}IChunkGeneratorFactory",
            "net.minecraftforge.common.world.ForgeWorldType${'$'}IBasicChunkGeneratorFactory" to "net.minecraftforge.common.world.ForgeWorldPreset${'$'}IBasicChunkGeneratorFactory",
            "net.minecraft.util.registry.DynamicRegistries${'$'}Impl" to "net.minecraft.core.RegistryAccess${'$'}Frozen",
            "net.minecraft.core.RegistryAccess${'$'}Impl" to "net.minecraft.core.RegistryAccess${'$'}Frozen",
            "net.minecraft.world.gen.settings.StructureSeparationSettings" to "net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement",
            "net.minecraft.world.gen.settings.StructureSpreadSettings" to "net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement",
            "net.minecraft.block.TallSeaGrassBlock" to "net.minecraft.world.level.block.TallSeagrassBlock",
            "net.minecraft.world.level.block.TallSeaGrassBlock" to "net.minecraft.world.level.block.TallSeagrassBlock",
        )

        /** Verified Forge/client field renames absent from Mojmap/MCP CSV diffs (including Yarn-mixed aliases). */
        private val FORGE_FIELD_RENAMES = mapOf(
            ("net.minecraft.client.gui.screens.Screen" to "textRenderer") to FieldTarget("font", "f_96547_"),
            ("net.minecraft.client.gui.screens.Screen" to "client") to FieldTarget("minecraft", "f_96541_"),
            ("net.minecraft.network.chat.CommonComponents" to "BACK") to FieldTarget("GUI_BACK", "f_130985_"),
            ("net.minecraft.network.chat.CommonComponents" to "YES") to FieldTarget("GUI_YES", "f_130982_"),
            ("net.minecraft.network.chat.CommonComponents" to "NO") to FieldTarget("GUI_NO", "f_130983_"),
            ("net.minecraft.network.chat.CommonComponents" to "CANCEL") to FieldTarget("GUI_CANCEL", "f_130984_"),
            ("net.minecraft.network.chat.CommonComponents" to "DONE") to FieldTarget("GUI_DONE", "f_130986_"),
            ("net.minecraft.network.chat.CommonComponents" to "PROCEED") to FieldTarget("GUI_PROCEED", "f_130987_"),
            ("net.minecraft.client.Options" to "keySneak") to FieldTarget("keyShift", "f_92090_"),
            ("net.minecraft.world.entity.Entity" to "world") to FieldTarget("level", "f_19853_"),
            ("net.minecraft.world.level.block.Blocks" to "GRASS_PATH") to FieldTarget("DIRT_PATH", "f_152481_"),
            ("net.minecraft.world.level.levelgen.feature.StructureFeature" to "NETHER_BRIDGE") to FieldTarget("FORTRESS", "f_67031_"),
            ("net.minecraft.world.level.biome.Biomes" to "DESERT_HILLS") to FieldTarget("DESERT", ""),
            ("net.minecraft.world.level.biome.Biomes" to "DESERT_LAKES") to FieldTarget("DESERT", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MOUNTAIN_EDGE") to FieldTarget("WINDSWEPT_HILLS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MOUNTAINS") to FieldTarget("WINDSWEPT_HILLS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "GRAVELLY_MOUNTAINS") to FieldTarget("WINDSWEPT_GRAVELLY_HILLS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MODIFIED_GRAVELLY_MOUNTAINS") to FieldTarget("WINDSWEPT_GRAVELLY_HILLS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "WOODED_MOUNTAINS") to FieldTarget("WINDSWEPT_FOREST", ""),
            ("net.minecraft.world.level.biome.Biomes" to "WOODED_HILLS") to FieldTarget("FOREST", ""),
            ("net.minecraft.world.level.biome.Biomes" to "BIRCH_FOREST_HILLS") to FieldTarget("BIRCH_FOREST", ""),
            ("net.minecraft.world.level.biome.Biomes" to "TALL_BIRCH_HILLS") to FieldTarget("OLD_GROWTH_BIRCH_FOREST", ""),
            ("net.minecraft.world.level.biome.Biomes" to "TALL_BIRCH_FOREST") to FieldTarget("OLD_GROWTH_BIRCH_FOREST", ""),
            ("net.minecraft.world.level.biome.Biomes" to "DARK_FOREST_HILLS") to FieldTarget("DARK_FOREST", ""),
            ("net.minecraft.world.level.biome.Biomes" to "TAIGA_HILLS") to FieldTarget("TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "TAIGA_MOUNTAINS") to FieldTarget("TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SNOWY_TAIGA_HILLS") to FieldTarget("SNOWY_TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SNOWY_TAIGA_MOUNTAINS") to FieldTarget("SNOWY_TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "GIANT_TREE_TAIGA") to FieldTarget("OLD_GROWTH_PINE_TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "GIANT_TREE_TAIGA_HILLS") to FieldTarget("OLD_GROWTH_PINE_TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "GIANT_SPRUCE_TAIGA") to FieldTarget("OLD_GROWTH_SPRUCE_TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "GIANT_SPRUCE_TAIGA_HILLS") to FieldTarget("OLD_GROWTH_SPRUCE_TAIGA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "JUNGLE_HILLS") to FieldTarget("JUNGLE", ""),
            ("net.minecraft.world.level.biome.Biomes" to "JUNGLE_EDGE") to FieldTarget("SPARSE_JUNGLE", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MODIFIED_JUNGLE") to FieldTarget("JUNGLE", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MODIFIED_JUNGLE_EDGE") to FieldTarget("SPARSE_JUNGLE", ""),
            ("net.minecraft.world.level.biome.Biomes" to "BAMBOO_JUNGLE_HILLS") to FieldTarget("BAMBOO_JUNGLE", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SWAMP_HILLS") to FieldTarget("SWAMP", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SHATTERED_SAVANNA") to FieldTarget("WINDSWEPT_SAVANNA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SHATTERED_SAVANNA_PLATEAU") to FieldTarget("WINDSWEPT_SAVANNA", ""),
            ("net.minecraft.world.level.biome.Biomes" to "WOODED_BADLANDS_PLATEAU") to FieldTarget("WOODED_BADLANDS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MODIFIED_WOODED_BADLANDS_PLATEAU") to FieldTarget("WOODED_BADLANDS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "BADLANDS_PLATEAU") to FieldTarget("BADLANDS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MODIFIED_BADLANDS_PLATEAU") to FieldTarget("BADLANDS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SNOWY_TUNDRA") to FieldTarget("SNOWY_PLAINS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "SNOWY_MOUNTAINS") to FieldTarget("SNOWY_PLAINS", ""),
            ("net.minecraft.world.level.biome.Biomes" to "STONE_SHORE") to FieldTarget("STONY_SHORE", ""),
            ("net.minecraft.world.level.biome.Biomes" to "MUSHROOM_FIELD_SHORE") to FieldTarget("MUSHROOM_FIELDS", ""),
            ("net.minecraft.world.entity.ai.memory.MemoryModuleType" to "MOBS") to FieldTarget("NEAREST_LIVING_ENTITIES", ""),
            ("net.minecraft.world.entity.ai.memory.MemoryModuleType" to "VISIBLE_MOBS") to FieldTarget("NEAREST_VISIBLE_LIVING_ENTITIES", ""),
            ("net.minecraft.world.entity.ai.memory.MemoryModuleType" to "NEAREST_VISIBLE_TARGETABLE_PLAYER") to FieldTarget("NEAREST_VISIBLE_ATTACKABLE_PLAYER", ""),
            ("net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer" to "field_236906_d_") to FieldTarget("baseHeight", ""),
            ("net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer" to "field_236907_e_") to FieldTarget("heightRandA", ""),
            ("net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer" to "field_236908_f_") to FieldTarget("heightRandB", ""),
            ("net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration" to "leavesProvider") to FieldTarget("foliageProvider", ""),
            ("net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration" to "forcePlacement") to FieldTarget("forceDirt", ""),
        )

        /** Verified Forge/client API method renames absent from Mojmap/MCP CSV diffs. */
        private val FORGE_METHOD_RENAMES = listOf(
            MethodKey("net.minecraftforge.common.extensions.IForgeBlock", "getPickBlock", 5) to
                MethodTarget("getCloneItemStack", "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/phys/HitResult;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/world/item/ItemStack;", "getCloneItemStack"),
            MethodKey("net.minecraftforge.common.extensions.IForgeBlock", "canCreatureSpawn", 5) to
                MethodTarget("isValidSpawn", "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/SpawnPlacements\$Type;Lnet/minecraft/world/entity/EntityType;)Z", "isValidSpawn"),
            MethodKey("net.minecraftforge.common.extensions.IForgeBlock", "removedByPlayer", 6) to
                MethodTarget("onDestroyedByPlayer", "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;ZLnet/minecraft/world/level/material/FluidState;)Z", "onDestroyedByPlayer"),
            MethodKey("net.minecraft.world.entity.Entity", "isNonBoss", 0) to
                MethodTarget("canChangeDimensions", "()Z", "m_6072_"),
            MethodKey("net.minecraftforge.common.extensions.IForgeBlockState", "getPickBlock", 4) to
                MethodTarget("getCloneItemStack", "(Lnet/minecraft/world/phys/HitResult;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/world/item/ItemStack;", "getCloneItemStack"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "from", 1) to
                MethodTarget("copy", "(Lnet/minecraft/world/level/block/state/BlockBehaviour;)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60926_"),
            MethodKey("net.minecraft.client.gui.screens.Screen", "addButton", 1) to
                MethodTarget("addRenderableWidget", "(Lnet/minecraft/client/gui/components/events/GuiEventListener;)Lnet/minecraft/client/gui/components/events/GuiEventListener;", "m_142416_"),
            MethodKey("net.minecraft.client.gui.components.AbstractWidget", "isHovered", 0) to
                MethodTarget("isHoveredOrFocused", "()Z", "m_198029_"),
            MethodKey("com.mojang.blaze3d.systems.RenderSystem", "color4f", 4) to
                MethodTarget("setShaderColor", "(FFFF)V", "setShaderColor"),
            MethodKey("net.minecraft.client.resources.language.I18n", "format", 1) to
                MethodTarget("get", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;", "m_118938_"),
            MethodKey("net.minecraft.client.resources.language.I18n", "format", 2) to
                MethodTarget("get", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;", "m_118938_"),
            MethodKey("net.minecraft.client.resources.language.I18n", "format", 3) to
                MethodTarget("get", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;", "m_118938_"),
            MethodKey("net.minecraft.client.resources.language.I18n", "format", 4) to
                MethodTarget("get", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;", "m_118938_"),
            MethodKey("net.minecraft.core.Direction", "getHorizontalIndex", 0) to
                MethodTarget("get2DDataValue", "()I", "m_122416_"),
            MethodKey("net.minecraft.world.level.block.entity.BlockEntityType\$Builder", "create", 2) to
                MethodTarget("of", "(Lnet/minecraft/world/level/block/entity/BlockEntityType\$BlockEntitySupplier;[Lnet/minecraft/world/level/block/Block;)Lnet/minecraft/world/level/block/entity/BlockEntityType\$Builder;", "m_155273_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "notSolid", 0) to
                MethodTarget("noOcclusion", "()Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60955_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "doesNotBlockMovement", 0) to
                MethodTarget("noCollission", "()Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60910_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "hardnessAndResistance", 1) to
                MethodTarget("strength", "(F)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60978_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "hardnessAndResistance", 2) to
                MethodTarget("strength", "(FF)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60913_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "setLightLevel", 1) to
                MethodTarget("lightLevel", "(Ljava/util/function/ToIntFunction;)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60953_"),
            MethodKey("net.minecraft.nbt.DoubleTag", "of", 1) to
                MethodTarget("valueOf", "(D)Lnet/minecraft/nbt/DoubleTag;", "m_128500_"),
            MethodKey("net.minecraft.nbt.FloatTag", "of", 1) to
                MethodTarget("valueOf", "(F)Lnet/minecraft/nbt/FloatTag;", "m_128566_"),
            MethodKey("net.minecraft.nbt.IntTag", "of", 1) to
                MethodTarget("valueOf", "(I)Lnet/minecraft/nbt/IntTag;", "m_128679_"),
            MethodKey("net.minecraft.nbt.LongTag", "of", 1) to
                MethodTarget("valueOf", "(J)Lnet/minecraft/nbt/LongTag;", "m_128882_"),
            MethodKey("net.minecraft.nbt.ShortTag", "of", 1) to
                MethodTarget("valueOf", "(S)Lnet/minecraft/nbt/ShortTag;", "m_129258_"),
            MethodKey("net.minecraft.nbt.ByteTag", "of", 1) to
                MethodTarget("valueOf", "(B)Lnet/minecraft/nbt/ByteTag;", "m_128266_"),
            MethodKey("net.minecraft.nbt.ByteTag", "of", 1) to
                MethodTarget("valueOf", "(Z)Lnet/minecraft/nbt/ByteTag;", "m_128273_"),
            MethodKey("net.minecraft.nbt.StringTag", "of", 1) to
                MethodTarget("valueOf", "(Ljava/lang/String;)Lnet/minecraft/nbt/StringTag;", "m_129297_"),
            MethodKey("net.minecraft.client.Minecraft", "updateWindowTitle", 0) to
                MethodTarget("updateTitle", "()V", "m_91398_"),
            MethodKey("net.minecraft.client.Minecraft", "displayGuiScreen", 1) to
                MethodTarget("setScreen", "(Lnet/minecraft/client/gui/screens/Screen;)V", "m_91152_"),
            MethodKey("net.minecraft.client.Minecraft", "isSingleplayer", 0) to
                MethodTarget("isLocalServer", "()Z", "m_91090_"),
            MethodKey("com.mojang.blaze3d.platform.TextureUtil", "readAllToByteBuffer", 1) to
                MethodTarget("readResource", "(Ljava/io/InputStream;)Ljava/nio/ByteBuffer;", "m_84942_"),
            MethodKey("net.minecraft.client.gui.screens.SimpleOptionsSubScreen", "updateNarratorButtonText", 0) to
                MethodTarget("updateNarratorButton", "()V", "m_96669_"),
            MethodKey("net.minecraft.client.gui.components.MultiLineLabel", "method_30890", 3) to
                MethodTarget("create", "(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/FormattedText;I)Lnet/minecraft/client/gui/components/MultiLineLabel;", "m_94341_"),
            MethodKey("net.minecraft.client.gui.components.MultiLineLabel", "method_30887", 0) to
                MethodTarget("getLineCount", "()I", "m_5770_"),
            MethodKey("net.minecraft.client.KeyMapping", "getBoundKeyLocalizedText", 0) to
                MethodTarget("getTranslatedKeyMessage", "()Lnet/minecraft/network/chat/Component;", "m_90863_"),
            MethodKey("net.minecraft.world.level.storage.LevelStorageSource\$LevelStorageAccess", "getLevelSummary", 0) to
                MethodTarget("getSummary", "()Lnet/minecraft/world/level/storage/LevelSummary;", "m_78308_"),
            MethodKey("net.minecraft.world.level.storage.LevelSummary", "method_29586", 0) to
                MethodTarget("levelVersion", "()Lnet/minecraft/world/level/storage/LevelVersion;", "m_193044_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase", "isIn", 1) to
                MethodTarget("is", "(Lnet/minecraft/world/level/block/Block;)Z", "m_60713_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase", "isIn", 1) to
                MethodTarget("is", "(Lnet/minecraft/tags/TagKey;)Z", "m_204336_"),
            MethodKey("net.minecraftforge.client.event.EntityViewRenderEvent\$RenderFogEvent", "getType", 0) to
                MethodTarget("getMode", "()Lnet/minecraft/client/renderer/FogRenderer\$FogMode;", "getMode"),
            MethodKey("net.minecraftforge.client.event.ScreenOpenEvent", "getGui", 0) to
                MethodTarget("getScreen", "()Lnet/minecraft/client/gui/screens/Screen;", "getScreen"),
            MethodKey("net.minecraftforge.client.event.ScreenOpenEvent", "setGui", 1) to
                MethodTarget("setScreen", "(Lnet/minecraft/client/gui/screens/Screen;)V", "setScreen"),
            MethodKey("net.minecraftforge.client.ForgeHooksClient", "getDefaultWorldType", 0) to
                MethodTarget("getDefaultWorldPreset", "()Ljava/util/Optional;", "getDefaultWorldPreset"),
            MethodKey("net.minecraftforge.client.ForgeHooksClient", "getBiomeGeneratorTypeScreenFactory", 2) to
                MethodTarget("getPresetEditor", "(Ljava/util/Optional;Lnet/minecraft/client/gui/screens/worldselection/WorldPreset\$PresetEditor;)Lnet/minecraft/client/gui/screens/worldselection/WorldPreset\$PresetEditor;", "getPresetEditor"),
            MethodKey("net.minecraftforge.client.ForgeHooksClient", "hasBiomeGeneratorSettingsOptionsScreen", 1) to
                MethodTarget("hasPresetEditor", "(Ljava/util/Optional;)Z", "hasPresetEditor"),
            MethodKey("net.minecraftforge.client.ForgeHooksClient", "getBiomeGeneratorTypeFromGenerator", 1) to
                MethodTarget("getWorldPresetFromGenerator", "(Lnet/minecraft/world/level/levelgen/WorldGenSettings;)Ljava/util/Optional;", "getWorldPresetFromGenerator"),
            MethodKey("net.minecraft.client.gui.screens.worldselection.CreateWorldScreen", "updateDisplayOptions", 0) to
                MethodTarget("refreshWorldGenSettingsVisibility", "()V", "m_170198_"),
            MethodKey("net.minecraft.tags.TagKey", "getName", 0) to
                MethodTarget("location", "()Lnet/minecraft/resources/ResourceLocation;", "location"),
            MethodKey("net.minecraft.world.entity.Entity", "getBlockPos", 0) to
                MethodTarget("blockPosition", "()Lnet/minecraft/core/BlockPos;", "m_142538_"),
            MethodKey("net.minecraft.world.entity.Entity", "getEntityWorld", 0) to
                MethodTarget("getCommandSenderWorld", "()Lnet/minecraft/world/level/Level;", "m_9236_"),
            MethodKey("net.minecraft.client.renderer.entity.player.PlayerRenderer", "setupTransforms", 5) to
                MethodTarget("setupRotations", "(Lnet/minecraft/client/player/AbstractClientPlayer;Lcom/mojang/blaze3d/vertex/PoseStack;FFF)V", "m_7523_"),
            MethodKey("net.minecraft.client.gui.GuiComponent", "drawCenteredText", 6) to
                MethodTarget("drawCenteredString", "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V", "m_93208_"),
            MethodKey("net.minecraft.world.level.pathfinder.WalkNodeEvaluator", "getPathNodeType", 10) to
                MethodTarget("getBlockPathType", "(Lnet/minecraft/world/level/BlockGetter;IIILnet/minecraft/world/entity/Mob;IIIZZ)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;", "m_7209_"),
            MethodKey("net.minecraft.world.level.storage.WorldData", "getLifecycle", 0) to
                MethodTarget("worldGenSettingsLifecycle", "()Lcom/mojang/serialization/Lifecycle;", "m_5754_"),
            MethodKey("com.mojang.blaze3d.platform.Window", "setWindowIcon", 2) to
                MethodTarget("setIcon", "(Ljava/io/InputStream;Ljava/io/InputStream;)V", "m_85380_"),
            MethodKey("com.mojang.blaze3d.platform.InputConstants", "getInputByCode", 2) to
                MethodTarget("getKey", "(II)Lcom/mojang/blaze3d/platform/InputConstants\$Key;", "m_84827_"),
            MethodKey("net.minecraftforge.client.event.TextureStitchEvent", "getMap", 0) to
                MethodTarget("getAtlas", "()Lnet/minecraft/client/renderer/texture/TextureAtlas;", "getAtlas"),
            MethodKey("net.minecraftforge.client.event.EntityViewRenderEvent", "getInfo", 0) to
                MethodTarget("getCamera", "()Lnet/minecraft/client/Camera;", "getCamera"),
            MethodKey("net.minecraft.world.level.material.FluidState", "func_206884_a", 1) to
                MethodTarget("is", "(Lnet/minecraft/tags/TagKey;)Z", "m_205070_"),
            MethodKey("net.minecraft.world.level.material.FluidState", "isTagged", 1) to
                MethodTarget("is", "(Lnet/minecraft/tags/TagKey;)Z", "m_205070_"),
            MethodKey("com.mojang.blaze3d.systems.RenderSystem", "color3f", 3) to
                MethodTarget("setShaderColor", "(FFFF)V", "setShaderColor"),
            MethodKey("net.minecraft.world.level.biome.Biome", "getTemperature", 1) to
                MethodTarget("getBaseTemperature", "()F", "m_47554_"),
            MethodKey("net.minecraft.world.entity.LivingEntity", "canSee", 1) to
                MethodTarget("hasLineOfSight", "(Lnet/minecraft/world/entity/Entity;)Z", "m_142582_"),
            MethodKey("net.minecraft.world.entity.ai.sensing.Sensing", "canSee", 1) to
                MethodTarget("hasLineOfSight", "(Lnet/minecraft/world/entity/Entity;)Z", "m_148306_"),
            MethodKey("net.minecraft.client.renderer.block.BlockRenderDispatcher", "renderBlock", 5) to
                MethodTarget("renderSingleBlock", "(Lnet/minecraft/world/level/block/state/BlockState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V", "m_110912_"),
            MethodKey("net.minecraft.client.renderer.block.BlockRenderDispatcher", "renderBlock", 6) to
                MethodTarget("renderSingleBlock", "(Lnet/minecraft/world/level/block/state/BlockState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraftforge/client/model/data/IModelData;)V", "m_110912_"),
            MethodKey("net.minecraft.world.entity.ai.targeting.TargetingConditions", "allowUnseeable", 0) to
                MethodTarget("ignoreLineOfSight", "()Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;", "m_148355_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase", "getSlipperiness", 3) to
                MethodTarget("getFriction", "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F", "getFriction"),
            MethodKey("net.minecraftforge.common.extensions.IForgeBlockState", "getSlipperiness", 3) to
                MethodTarget("getFriction", "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F", "getFriction"),
            MethodKey("net.minecraft.world.BossEvent", "setPercent", 1) to
                MethodTarget("setProgress", "(F)V", "m_142711_"),
            MethodKey("net.minecraft.world.level.EntityGetter", "getLoadedEntitiesOfClass", 2) to
                MethodTarget("getEntitiesOfClass", "(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;", "m_45976_"),
            MethodKey("net.minecraft.world.level.EntityGetter", "getLoadedEntitiesOfClass", 3) to
                MethodTarget("getEntitiesOfClass", "(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;", "m_6443_"),
            MethodKey("net.minecraft.world.entity.Entity", "remove", 0) to
                MethodTarget("discard", "()V", "m_146870_"),
            MethodKey("net.minecraft.world.entity.Entity", "makeFlySound", 0) to
                MethodTarget("isFlapping", "()Z", "m_142039_"),
            MethodKey("net.minecraft.world.item.ItemUtils", "useDrink", 3) to
                MethodTarget("startUsingInstantly", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResultHolder;", "m_150959_"),
            MethodKey("net.minecraft.world.level.block.FallingBlock", "onEndFalling", 5) to
                MethodTarget("onLand", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/item/FallingBlockEntity;)V", "onLand"),
            MethodKey("net.minecraft.world.level.block.Fallable", "onEndFalling", 5) to
                MethodTarget("onLand", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/item/FallingBlockEntity;)V", "onLand"),
            MethodKey("net.minecraft.world.item.crafting.ShapedRecipe", "deserializeItem", 1) to
                MethodTarget("itemStackFromJson", "(Lcom/google/gson/JsonObject;)Lnet/minecraft/world/item/ItemStack;", "m_151274_"),
            MethodKey("net.minecraft.world.item.crafting.ShapedRecipe", "func_199798_a", 1) to
                MethodTarget("itemStackFromJson", "(Lcom/google/gson/JsonObject;)Lnet/minecraft/world/item/ItemStack;", "m_151274_"),
            MethodKey("net.minecraft.util.StringRepresentable", "getString", 0) to
                MethodTarget("getSerializedName", "()Ljava/lang/String;", "m_7912_"),
            MethodKey("net.minecraft.world.level.block.DoubleBlockCombiner${'$'}Combiner", "func_225537_b_", 0) to
                MethodTarget("acceptNone", "()Ljava/lang/Object;", "m_6497_"),
            MethodKey("net.minecraft.world.item.enchantment.Enchantment", "canVillagerTrade", 0) to
                MethodTarget("isTradeable", "()Z", "m_6594_"),
            MethodKey("net.minecraft.world.entity.projectile.Projectile", "func_230298_a_", 1) to
                MethodTarget("canHitEntity", "(Lnet/minecraft/world/entity/Entity;)Z", "m_5603_"),
            MethodKey("net.minecraft.world.item.crafting.Ingredient", "hasNoMatchingItems", 0) to
                MethodTarget("isEmpty", "()Z", "m_43947_"),
            MethodKey("net.minecraftforge.client.event.RenderLevelLastEvent", "getPartialTicks", 0) to
                MethodTarget("getPartialTick", "()F", "getPartialTick"),
            MethodKey("net.minecraft.world.entity.ai.Brain", "setDefaultActivities", 1) to
                MethodTarget("setCoreActivities", "(Ljava/util/Set;)V", "m_21889_"),
            MethodKey("net.minecraft.world.entity.ai.navigation.PathNavigation", "getPathToEntity", 2) to
                MethodTarget("createPath", "(Lnet/minecraft/world/entity/Entity;I)Lnet/minecraft/world/level/pathfinder/Path;", "m_6570_"),
            MethodKey("net.minecraft.world.entity.ai.goal.target.TargetGoal", "getTargetDistance", 0) to
                MethodTarget("getFollowDistance", "()D", "m_7623_"),
            MethodKey("net.minecraft.world.item.MapItem", "getMapData", 2) to
                MethodTarget("getSavedData", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;)Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;", "m_42853_"),
            MethodKey("net.minecraft.world.entity.LivingEntity", "getCreatureAttribute", 0) to
                MethodTarget("getMobType", "()Lnet/minecraft/world/entity/MobType;", "m_6336_"),
            MethodKey("net.minecraft.world.level.LevelReader", "getHeight", 2) to
                MethodTarget("getHeightmapPos", "(Lnet/minecraft/world/level/levelgen/Heightmap${'$'}Types;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/BlockPos;", "m_5452_"),
            MethodKey("net.minecraft.world.level.EntityGetter", "getEntitiesWithinAABB", 2) to
                MethodTarget("getEntitiesOfClass", "(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;", "m_45976_"),
            MethodKey("net.minecraft.world.level.EntityGetter", "getEntitiesWithinAABB", 3) to
                MethodTarget("getEntitiesOfClass", "(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;", "m_6443_"),
            MethodKey("net.minecraft.data.recipes.RecipeBuilder", "build", 1) to
                MethodTarget("save", "(Ljava/util/function/Consumer;)V", "m_176498_"),
            MethodKey("net.minecraft.data.recipes.RecipeBuilder", "build", 2) to
                MethodTarget("save", "(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V", "m_176500_"),
            MethodKey("net.minecraft.world.item.Item", "getTranslationKey", 0) to
                MethodTarget("getDescriptionId", "()Ljava/lang/String;", "m_5524_"),
            MethodKey("net.minecraft.world.level.chunk.ChunkGenerator", "getGroundHeight", 0) to
                MethodTarget("getSeaLevel", "()I", "m_6337_"),
            MethodKey("net.minecraft.world.entity.Entity", "isEntityEqual", 1) to
                MethodTarget("is", "(Lnet/minecraft/world/entity/Entity;)Z", "m_7306_"),
            MethodKey("net.minecraft.world.level.levelgen.structure.BoundingBox", "expandTo", 1) to
                MethodTarget("encapsulate", "(Lnet/minecraft/world/level/levelgen/structure/BoundingBox;)Lnet/minecraft/world/level/levelgen/structure/BoundingBox;", "m_162386_"),
            MethodKey("net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer${'$'}FoliageAttachment", "func_236763_a_", 0) to
                MethodTarget("pos", "()Lnet/minecraft/core/BlockPos;", "m_161451_"),
            MethodKey("net.minecraft.world.entity.monster.PatrollingMonster", "notInRaid", 0) to
                MethodTarget("canJoinPatrol", "()Z", "m_33064_"),
            MethodKey("net.minecraft.world.level.biome.Biome${'$'}BiomeBuilder", "withGenerationSettings", 1) to
                MethodTarget("generationSettings", "(Lnet/minecraft/world/level/biome/BiomeGenerationSettings;)Lnet/minecraft/world/level/biome/Biome${'$'}BiomeBuilder;", "m_47597_"),
            MethodKey("net.minecraft.world.level.storage.loot.functions.CopyBlockState\$Builder", "func_227552_a_", 1) to
                MethodTarget("copy", "(Lnet/minecraft/world/level/block/state/properties/Property;)Lnet/minecraft/world/level/storage/loot/functions/CopyBlockState\$Builder;", "m_80084_"),
            MethodKey("net.minecraft.world.level.storage.loot.functions.CopyNbtFunction", "simpleBuilder", 1) to
                MethodTarget("copyData", "(Lnet/minecraft/world/level/storage/loot/providers/nbt/NbtProvider;)Lnet/minecraft/world/level/storage/loot/functions/CopyNbtFunction\$Builder;", "m_165180_"),
            MethodKey("net.minecraft.world.level.storage.loot.functions.CopyNbtFunction", "builder", 1) to
                MethodTarget("copyData", "(Lnet/minecraft/world/level/storage/loot/providers/nbt/NbtProvider;)Lnet/minecraft/world/level/storage/loot/functions/CopyNbtFunction\$Builder;", "m_165180_"),
            MethodKey("net.minecraft.data.loot.BlockLoot", "registerLootTable", 2) to
                MethodTarget("add", "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/storage/loot/LootTable\$Builder;)V", "m_124104_"),
            MethodKey("net.minecraft.data.tags.TagsProvider", "getOrCreateBuilder", 1) to
                MethodTarget("tag", "(Lnet/minecraft/tags/TagKey;)Lnet/minecraft/data/tags/TagsProvider\$TagAppender;", "m_206424_"),
            MethodKey("net.minecraftforge.common.extensions.IForgeBlockState", "removedByPlayer", 5) to
                MethodTarget("onDestroyedByPlayer", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;ZLnet/minecraft/world/level/material/FluidState;)Z", "onDestroyedByPlayer"),
            MethodKey("net.minecraft.world.level.material.Fluid", "isIn", 1) to
                MethodTarget("is", "(Lnet/minecraft/tags/TagKey;)Z", "m_205067_"),
            MethodKey("net.minecraft.world.entity.Entity", "isGlowing", 0) to
                MethodTarget("isCurrentlyGlowing", "()Z", "m_142038_"),
            MethodKey("net.minecraftforge.client.event.ScreenEvent", "getGui", 0) to
                MethodTarget("getScreen", "()Lnet/minecraft/client/gui/screens/Screen;", "getScreen"),
            MethodKey("net.minecraftforge.client.event.ContainerScreenEvent", "getGuiContainer", 0) to
                MethodTarget("getContainerScreen", "()Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;", "getContainerScreen"),
            MethodKey("net.minecraftforge.client.event.ContainerScreenEvent\$DrawBackground", "getMatrixStack", 0) to
                MethodTarget("getPoseStack", "()Lcom/mojang/blaze3d/vertex/PoseStack;", "getPoseStack"),
            MethodKey("net.minecraft.world.level.storage.loot.providers.number.ConstantValue", "of", 1) to
                MethodTarget("exactly", "(F)Lnet/minecraft/world/level/storage/loot/providers/number/ConstantValue;", "m_165692_"),
            MethodKey("net.minecraft.world.level.storage.loot.providers.number.UniformGenerator", "of", 2) to
                MethodTarget("between", "(FF)Lnet/minecraft/world/level/storage/loot/providers/number/UniformGenerator;", "m_165780_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "variableOpacity", 0) to
                MethodTarget("dynamicShape", "()Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60988_"),
            MethodKey("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "tickRandomly", 0) to
                MethodTarget("randomTicks", "()Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;", "m_60977_"),
            MethodKey("net.minecraft.data.worldgen.BiomeDefaultFeatures", "addDefaultCarvers", 1) to
                MethodTarget("addDefaultCarversAndLakes", "(Lnet/minecraft/world/level/biome/BiomeGenerationSettings\$Builder;)V", "m_194720_"),
        )

        private fun readLines(resource: String, gzipped: Boolean): Sequence<String> {
            val stream = requireNotNull(Forge1165To1182Mappings::class.java.getResourceAsStream("$PREFIX/$resource")) {
                "Missing mapping resource $PREFIX/$resource"
            }
            val unwrapped = if (gzipped) GZIPInputStream(stream) else stream
            return BufferedReader(InputStreamReader(unwrapped, StandardCharsets.UTF_8)).lineSequence()
        }

        private fun load(): Forge1165To1182Mappings {
            val mcpToOff = HashMap<String, String>(8192)
            readLines("class-renames.tsv", gzipped = false).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 2) mcpToOff[parts[0]] = parts[1]
            }
            val offDelta = HashMap<String, String>(128)
            readLines("official-1165-to-1182-classes.tsv", gzipped = false).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 2) offDelta[parts[0]] = parts[1]
            }
            val fields = HashMap<Pair<String, String>, FieldTarget>(32768)
            readLines("field-renames.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 4) {
                    fields[parts[0] to parts[1]] = FieldTarget(parts[2], parts[3])
                }
            }
            for ((key, target) in FORGE_FIELD_RENAMES) {
                fields[key] = target
            }
            val methods = HashMap<MethodKey, MutableList<MethodTarget>>(65536)
            readLines("method-renames.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 6) {
                    val key = MethodKey(parts[0], parts[1], parts[2].toInt())
                    methods.getOrPut(key) { mutableListOf() } += MethodTarget(parts[3], parts[4], parts[5])
                }
            }
            for ((key, target) in FORGE_METHOD_RENAMES) {
                methods.getOrPut(key) { mutableListOf() } += target
            }
            val srgFields = HashMap<Pair<String, String>, String>(32768)
            val srgMethods = HashMap<Triple<String, String, String>, String>(65536)
            readLines("srg-1182.tsv.gz", gzipped = true).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                if (parts.size >= 5) {
                    when (parts[0]) {
                        "F" -> srgFields[parts[1] to parts[2]] = parts[4]
                        "M" -> srgMethods[Triple(parts[1], parts[2], parts[3])] = parts[4]
                    }
                }
            }
            return Forge1165To1182Mappings(mcpToOff, offDelta, FORGE_CLASS_MOVES, fields, methods, srgFields, srgMethods)
        }
    }
}
