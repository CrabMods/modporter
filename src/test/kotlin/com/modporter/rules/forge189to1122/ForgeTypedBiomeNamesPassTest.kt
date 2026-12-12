package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBiomeNamesPassTest {
    @TempDir lateinit var temp: Path
    private val profile = ForgeTypedBiomeNames.profile
    private fun manifest(): Path {
        val manifest = System.getenv("MODPORTER_FORGE189_BIOME_NAMES_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return Path.of(requireNotNull(manifest))
    }
    private fun rule(path: Path = manifest()) = ForgeTypedPartialMathCohortPass(path, biomeNames = true)
    private fun java(root: Path, name: String, text: String): Path {
        val dir = Files.createDirectories(root.resolve("src/main/java"))
        return Files.writeString(dir.resolve("$name.java"), text)
    }

    @Test fun explicitSelectionReplacesOnlyInheritedLexicalRules() {
        val route = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(profile in provider.routeRuleInputProfiles)
        fun select(name: String) = provider.create(context, PipelineOptions(
            routeRuleInputs = temp.resolve("manifest"), validatedRouteRuleInputProfile = name))
        val previous = select(ForgeTypedPartialMathCohortPass.armorIndexProfile)
        val selected = select(profile)
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertEquals(setOf(ForgeTypedPartialMathCohortPass.armorIndexProfile), previous.first().registeredRuleIds)
        assertEquals(previous.drop(1).map { it.javaClass }, selected.drop(1).map { it.javaClass })
        assertTrue(selected.any { it is ForgeWorldProviderDimensionPass })
        assertTrue(selected.none { it is ForgeMathHelperSignaturePass || it is ForgeBlocksStaticFieldPass ||
            it is ForgeItemsStaticFieldPass || it is ForgeEntityWorldFieldPass })
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
    }

    private fun source(): String = """
        import java.util.ArrayList;
        import java.util.LinkedList;
        import java.util.List;
        import net.minecraft.world.biome.BiomeGenBase;
        import net.minecraftforge.common.BiomeDictionary.Type;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid="names")
        public final class Names {
            @Mod.EventHandler public void start(FMLPreInitializationEvent e) { Factory.load(); }
            static String merged;
            static void configure() {
                keep(describe(BiomeGenBase.megaTaiga, BiomeGenBase.birchForestHills, BiomeGenBase.megaTaiga),
                     describe(Type.PLAINS, Type.SNOWY, Type.PLAINS));
            }
            private static void keep(String[] first, String[] second) {
                merged = String.join(";", first) + String.join(",", second);
            }
            private static String[] describe(BiomeGenBase... values) {
                List<String> result = new LinkedList<String>();
                for (BiomeGenBase item : values) result.add(item.biomeName);
                return result.toArray(new String[result.size()]);
            }
            private static String[] describe(Type... values) {
                List<String> tags = new ArrayList<>();
                for (Type item : values) { tags.add(item.name()); }
                return tags.toArray(new String[tags.size()]);
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun factory() = "final class Factory {static void load(){ Names.configure(); }}"
    private val prefix = "net.minecraft.init.Biomes."
    private fun target() = source().replace("BiomeGenBase.megaTaiga", prefix+"REDWOOD_TAIGA")
        .replace("BiomeGenBase.birchForestHills", prefix+"BIRCH_FOREST_HILLS")
        .replace("BiomeGenBase", "Biome").replace("item.biomeName",
            "item == ${prefix}REDWOOD_TAIGA ? \"Mega Taiga\" : " +
                "item == ${prefix}BIRCH_FOREST_HILLS ? \"Birch Forest Hills\" : " +
                "java.util.Objects.requireNonNull((java.lang.String) null)")
        .replace("item.name()", "item.getName()")

    @Test fun exactRebindingPreservesOrderRepetitionAndOtherOwners() {
        val root = Files.createDirectory(temp.resolve("tree"))
        val p = rule()
        val file = java(root, "Names", source())
        val factory = java(root, "Factory", factory())
        val local = java(root,"Local","class Local {String biomeName; void setBiomeName(){biomeName=\"x\";}}")
        val other = listOf(factory,local).associateWith { Files.readString(it) }
        val preview = p.analyze(root)
        assertEquals(List(8) { profile }, preview.acceptedMatches, preview.toString())
        assertEquals(source(), Files.readString(file))
        val done = p.apply(root)
        assertEquals(List(8) { profile }, done.acceptedMatches, done.toString())
        assertEquals(1, done.changeCount)
        assertTrue(done.refusals.isEmpty() && done.fallbacks.isEmpty() && done.errors.isEmpty())
        assertEquals(target(), Files.readString(file))
        assertTrue("getBiomeName" !in Files.readString(file), "2859 physical servers strip the named getter")
        other.forEach { (path, text) -> assertEquals(text, Files.readString(path)) }
        val again = p.apply(root)
        assertTrue(again.errors.isEmpty() && again.refusals.isEmpty() && again.changes.isEmpty())
    }

    private fun held(i: Int, text: String, extra: String = "") {
        val root = Files.createDirectory(temp.resolve("veto$i"))
        val files = listOf(
            java(root, "Names", text),
            java(root, "Factory", factory()),
            java(root, "Extra", "import net.minecraft.world.biome.BiomeGenBase; class Extra { $extra }"),
            java(root, "Good", "import net.minecraft.init.Blocks; class Good { Object x=Blocks.bedrock; }")
        )
        val saved = files.associateWith { Files.readString(it) }
        val result = rule().apply(root)
        assertEquals(1, result.refusals.size, result.toString())
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
        saved.forEach { (path, before) -> assertEquals(before, Files.readString(path)) }
    }

    @Test fun vetoColdOrEscapingCallsAndWritesInAnyJavaFile() {
        for ((i, example) in listOf(
            "static { Factory.load(); }",
            "Runnable r = Names::configure;",
            "void change(BiomeGenBase b){b.biomeName=\"new\";}",
            "void extend(BiomeGenBase b){b.biomeName+=\"!\";}",
            "void set(BiomeGenBase b){b.setBiomeName(\"new\");}",
            "java.util.function.BiConsumer<BiomeGenBase,String> c = BiomeGenBase::setBiomeName;"
        ).withIndex()) held(i, source(), example)
    }

    @Test fun vetoAmbiguousIdsRemovedTagsAndDynamicCollectors() {
        val original = source()
        for ((i, example) in listOf(
            original.replace("BiomeGenBase.megaTaiga", "BiomeGenBase.ocean"),
            original.replace("Type.SNOWY", "Type.DESERT"),
            original.replace("Type.PLAINS", "Type.valueOf(\"PLAINS\")"),
            original.replace("item.biomeName", "item.biomeName.trim()"),
            original.replace("new LinkedList<String>()", "new LinkedList()"),
            original.replace("result.size()", "0"),
            original.replace("@Mod.EventHandler ", ""),
            original.replace("static void configure()", "static void describe(int n){} static void configure()")
        ).withIndex()) held(i, example)
    }

    @Test fun onlyUniqueStockNamesAndCommonTagsAreCatalogued() {
        val stock = ForgeTypedBiomeNames.data.lines().map { it.split('|') }
        assertEquals(39, stock.size)
        assertEquals((1..39).toList(), stock.map { it[2].toInt() })
        assertTrue(stock.none { it[0] == "ocean" || it[0] == "field_180279_ad" })
        val tags = ForgeTypedBiomeNames.tagData.split(Regex("\\s+"))
        assertEquals(29, tags.distinct().size)
        assertTrue(tags.none { it in setOf("DESERT", "FROZEN", "RARE", "VOID") })
    }
}
