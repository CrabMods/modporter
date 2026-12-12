package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockKeysPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedBlockKeys.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_BLOCK_KEY_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_DECORATION_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank())
        return PipelineOptions(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).first()

    @Test fun requiresThePinnedSharedCatalogAndPreservesDefaultSelection() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, PipelineOptions(routeRuleInputs = temp, validatedRouteRuleInputProfile = profile))
        }
        for (other in listOf(ForgeTypedProviderSlot.profile, ForgeNativeEventSlots.stackProfile, ForgeNativeEventSlots.profile)) {
            assertFailsWith<IllegalArgumentException> { provider.create(context, options().copy(validatedRouteRuleInputProfile = other)) }
        }
        val selected = provider.create(context, options())
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertTrue(selected.none { it is ForgeWorldProviderDimensionPass || it is ForgeBlocksStaticFieldPass })
    }

    private val source = """
        package sample;
        import net.minecraft.block.Block;
        import net.minecraft.util.ResourceLocation;
        import net.minecraftforge.fml.common.registry.GameData;
        import net.minecraftforge.fml.common.registry.GameRegistry;
        public class Selector {
            private Block value;
            public Selector(String[] parts){
                value = GameRegistry.findBlock(parts[0], parts[1]);
                if(value == null) this.value = Block.getBlockFromName(parts[0]);
            }
            public Block byKey(String domain, String path){return GameRegistry.findBlock(domain,path);}
            public Block byNumber(String s){Block b = net.minecraft.block.Block.getBlockFromName(s); return b;}
            public String name(){
                ResourceLocation k = GameData.getBlockRegistry().getNameForObject(this.value);
                return k.toString();
            }
            public String own(String input){return getBlockFromName(input);}
            private String getBlockFromName(String input){return input + ":other";}
        }
    """.trimIndent()
    private fun input(root: Path, text: String) = Files.writeString(
        Files.createDirectories(root.resolve("src/main/java/sample")).resolve("Selector.java"), text)

    @Test fun preserveNumericLookupsAndOnlyReplaceClosedStringProjections() {
        val path = input(temp, source)
        val pass = rule()
        val analysis = pass.analyze(temp)
        assertEquals(7, analysis.acceptedMatches.size, analysis.toString())
        assertEquals(source, Files.readString(path))
        val applied = pass.apply(temp)
        assertEquals(7, applied.acceptedMatches.size, applied.toString())
        val observations = Files.readAllLines(requireNotNull(options().routeRuleInputs)).drop(19)
        val pair = Forge189BlockRegistryInputs.read(observations).pair
        val owner = "com.modporter.runtime.forge1122.registry.NativeBlockKeys"
        val root = "(\"forge1122-native-block-keys/1\", \"$pair\", "
        val expected = source.replace("import net.minecraftforge.fml.common.registry.GameData;", "import $owner;")
            .replace("GameRegistry.findBlock(parts[0], parts[1])", "$owner.find" + root + "parts[0], parts[1])")
            .replace("GameRegistry.findBlock(domain,path)", "$owner.find" + root + "domain, path)")
            .replace("Block.getBlockFromName(parts[0])", "$owner.parse" + root + "parts[0])")
            .replace("net.minecraft.block.Block.getBlockFromName(s)", "$owner.parse" + root + "s)")
            .replace("ResourceLocation k = GameData.getBlockRegistry().getNameForObject(this.value)",
                "java.lang.String k = NativeBlockKeys.name" + root + "this.value)")
        assertEquals(expected, Files.readString(path))
        assertTrue(applied.notes.any { "Legacy block registry deployment" in it.toString() })
        assertFalse(Files.exists(temp.resolve("modporter-runtime")))
    }

    private fun refuse(i: Int, text: String, selected: PipelineOptions = options()) {
        val folder = temp.resolve("negative-$i")
        val path = input(folder, text)
        val result = provider.create(context, selected).first().apply(folder)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.refusals.isNotEmpty() || result.errors.isNotEmpty(), result.toString())
        assertEquals(text, Files.readString(path))
    }

    @Test fun rejectIndirectOwnerEffectsAndOverlappingRewrites() {
        val regular = "GameRegistry.findBlock(domain,path)"
        listOf("((GameRegistry)null).findBlock(domain,path)", "GameRegistry.findBlock(domain.trim(),path)",
            "GameRegistry./*keep*/findBlock(domain,path)", "GameRegistry.findBlock((domain),path)",
            "java.util.Objects.requireNonNull($regular)").forEachIndexed { i, unsafe ->
            refuse(i, source.replace(regular, unsafe))
        }
        refuse(5, source.replace("parts[1]", "parts[parts.length - 1]"))
        refuse(6, source.replace("private Block value", "public Block value"))
        refuse(7, source.replace("public class Selector {", "public class Selector { static class com {}"))
        refuse(8, source + "\nclass Holder {java.util.function.Function<String,Block> parse = Block::getBlockFromName;}")
    }

    @Test fun rejectEscapingResourceLocationOrChangedNullBehavior() {
        listOf("return String.valueOf(k);", "return k == null ? null : k.toString();",
            "Object alias = k; return alias.toString();", "return k.getResourcePath();")
            .forEachIndexed { i, unsafe -> refuse(i, source.replace("return k.toString();", unsafe)) }
        refuse(4, source.replace("ResourceLocation k =", "ResourceLocation other = null, k ="))
        refuse(5, source.replace("public class Selector {", "public class Selector { static class NativeBlockKeys {}"))
        refuse(6, source.replace("getNameForObject(this.value)", "getNameForObject((Block)this.value)"))
    }

    @Test fun validateAllPhaseContentsAndRejectUnknownData() {
        val lines = Files.readAllLines(requireNotNull(options().routeRuleInputs))
        val official = Files.readString(Path.of(lines[19]))
        fun snapshot(name: String, body: String) = Files.writeString(temp.resolve(name), body).toString()
        val extra = official + "198\tfixture:Registered\n"
        val valid = snapshot("two.tsv", extra + "alias\tfixture:lookup\tfixture:Registered\n")
        val good = Forge189BlockRegistryInputs.read(listOf(lines[19], valid, valid, valid))
        assertTrue(good.pair.substringBefore(':') != good.pair.substringAfter(':'))
        val bad = listOf(official.replaceFirst("minecraft:air", "minecraft:stone"),
            extra + "199\tfixture:registered\n", extra + "198\tfixture:second\n",
            extra + "4096\tfixture:overflow\n", extra + "alias\tfixture:x\tfixture:x\n",
            extra + "alias\tfixture:old\tfixture:missing\n", extra + "blocked\t199\n",
            extra.dropLast(1), extra + "alias\tfixture:Registered\tminecraft:air\n")
        bad.forEachIndexed { i, bytes ->
            val path = snapshot("reject-$i.tsv", bytes)
            assertFailsWith<IllegalArgumentException> { Forge189BlockRegistryInputs.read(List(4) { path }) }
        }
        assertFailsWith<IllegalArgumentException> {
            Forge189BlockRegistryInputs.read(listOf(lines[19], valid, lines[19], valid))
        }
    }

    @Test fun wrongRuntimeAndPhaseRolesNeverWrite() {
        val selected = options()
        val lines = Files.readAllLines(requireNotNull(selected.routeRuleInputs))
        for ((index, bad) in listOf(16 to "wrong-runtime", 17 to lines[15], 18 to "missing-block-phases")) {
            val path = temp.resolve("manifest-$index.txt")
            Files.write(path, lines.toMutableList().apply { set(index, bad) })
            refuse(index, source, selected.copy(routeRuleInputs = path))
        }
    }
}
