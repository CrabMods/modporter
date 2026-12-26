package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/**
 * Dynamic runtime transport for 1.21.1 `VillagerTradesEvent`, `WandererTradesEvent`, and `BasicItemListing`
 * when static JSON trade flattening (`Neo2612VillagerTrades`) did not consume the project's listeners
 * (for example event wrapper classes or runtime-dispatched trade registration APIs).
 */
internal class Neo2612DynamicVillagerTrades(
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins,
    private val markBaseHelperUsed: (Path) -> Unit
) {
    private var used = false

    companion object {
        const val VILLAGER_EVENT = "net.neoforged.neoforge.event.village.VillagerTradesEvent"
        const val WANDERER_EVENT = "net.neoforged.neoforge.event.village.WandererTradesEvent"
        const val BASIC_LISTING = "net.neoforged.neoforge.common.BasicItemListing"
        const val VILLAGER_TRADES = "net.minecraft.world.entity.npc.VillagerTrades"
        private val VILLAGER_TRADE_NESTED_TYPES = setOf(
            "ItemListing",
            "EmeraldForItems",
            "ItemsForEmeralds",
            "ItemsAndEmeraldsToItems",
            "EnchantedItemForEmeralds",
            "EnchantBookForEmeralds",
            "TippedArrowForItemsAndEmeralds",
            "DyedArmorForEmeralds",
            "EmeraldsForVillagerTypeItem",
            "SuspiciousStewForEmerald",
            "TreasureMapForEmeralds",
            "TypeSpecificTrade"
        )
        private const val VILLAGER_SOURCE = "net/minecraft/world/entity/npc/villager/Villager.java"
        private const val VILLAGER_SHA256 = "ca25ad43659e4e967e1c3b93e0afcae828f8e1f22468d0d0675793b6acd2dd0e"
        private const val WANDERER_SOURCE = "net/minecraft/world/entity/npc/wanderingtrader/WanderingTrader.java"
        private const val WANDERER_SHA256 = "41d84894586f07cb0ab862aeef497fc3ecc0a80ffbe6264a2a6070f24a296259"
    }

    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.server"
    private fun baseFqn(project: Path) = "${pkg(project)}.LegacyVillagerTrades"
    private fun runtimeFqn(project: Path) = "${pkg(project)}.LegacyVillagerTradesRuntime"
    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val mapping = buildMap {
            put(VILLAGER_EVENT, "${baseFqn(project)}.VillagerTradesEvent")
            put(WANDERER_EVENT, "${baseFqn(project)}.WandererTradesEvent")
            put(BASIC_LISTING, "${baseFqn(project)}.BasicItemListing")
            for (nested in VILLAGER_TRADE_NESTED_TYPES) {
                put("$VILLAGER_TRADES.$nested", "${baseFqn(project)}.$nested")
            }
        }
        val simpleNames = setOf("VillagerTradesEvent", "WandererTradesEvent", "BasicItemListing") + VILLAGER_TRADE_NESTED_TYPES
        val typeEdits = mutableListOf<Pair<ClassOrInterfaceType, String>>()
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit.nameAsString !in simpleNames) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            val target = mapping[fqn] ?: continue
            typeEdits += cit to target
        }
        val imports = unit.imports.filter {
            !it.isStatic && !it.isAsterisk && (it.nameAsString in mapping.keys || it.nameAsString == VILLAGER_TRADES)
        }
        if (typeEdits.isEmpty() && imports.isEmpty()) return emptyList()
        used = true
        markBaseHelperUsed(project)
        val runtime = runtimeFqn(project)
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyVillagerTradesMixin",
                source = resource("LegacyVillagerTradesMixin.java.template").replace("@RUNTIME@", runtime),
                target = "net.minecraft.world.entity.npc.villager.Villager",
                targetSource = VILLAGER_SOURCE,
                targetSourceSha256 = VILLAGER_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy dynamic villager trades"
            )
        )
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyWanderingTraderTradesMixin",
                source = resource("LegacyWanderingTraderTradesMixin.java.template").replace("@RUNTIME@", runtime),
                target = "net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader",
                targetSource = WANDERER_SOURCE,
                targetSourceSha256 = WANDERER_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy dynamic wandering trader trades"
            )
        )
        return listOf({
            for ((cit, target) in typeEdits) {
                if (cit.parentNode.isPresent) {
                    cit.replace(StaticJavaParser.parseClassOrInterfaceType(target))
                }
            }
            for (imp in imports) {
                if (!imp.parentNode.isPresent) continue
                if (imp.nameAsString == VILLAGER_TRADES) {
                    val remaining = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "VillagerTrades" } ||
                        unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any { it.nameAsString == "VillagerTrades" }
                    if (!remaining) imp.remove()
                } else {
                    imp.remove()
                }
            }
        })
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val p = pkg(project)
        val modId = Neo2612Datagen().modId(project)
        val text = resource("LegacyVillagerTradesRuntime.java.template")
            .replace("@PACKAGE@", p)
            .replace("@MODID@", modId)
        return mapOf(project.resolve("src/main/java/${p.replace('.', '/')}/LegacyVillagerTradesRuntime.java") to text)
    }
}
