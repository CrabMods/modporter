package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgeBakedModelReadsTest {
    @TempDir
    lateinit var root: Path

    private val ownerPath = "src/main/java/orchard/OrchardItems.java"
    private val callbackPath = "src/main/java/orchard/OrchardModels.java"
    private val assetPath = "src/main/resources/assets/orchard/models/item/glimmer_compass.json"
    private val owner = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        @Mod("orchard")
        public final class OrchardItems {
            private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "orchard");
            public static final RegistryObject<Item> GLIMMER_COMPASS =
                ITEMS.register("glimmer_compass", () -> new Item(new Item.Properties()));

            public OrchardItems() {
                ITEMS.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent() + "\n"

    private val callback = """
        package orchard;

        import net.minecraft.client.resources.model.BakedModel;
        import net.minecraft.client.resources.model.ModelResourceLocation;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ModelBakeEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class OrchardModels {
            private static BakedModel bakedCompass;

            @SubscribeEvent(receiveCanceled = true)
            public static void captureCompassModel(ModelBakeEvent event) {
                final ModelResourceLocation key = new ModelResourceLocation("orchard:glimmer_compass#inventory");
                bakedCompass = event.getModelRegistry().get(key);
            }
        }
    """.trimIndent() + "\n"

    private val model = """
        {
          "parent": "minecraft:item/generated",
          "textures": {
            "layer0": "minecraft:item/iron_ingot"
          }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryUsesTheSameOwnItemKeyAndLookupDuringTheCallback() {
        val s = put(ownerPath, owner)
        val b = put(callbackPath, callback)
        val asset = put(assetPath, model)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(3, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(callback, Files.readString(b))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(3, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(callback), Files.readString(b))
        assertEquals(owner, Files.readString(s))
        assertEquals(model, Files.readString(asset))
    }

    @Test
    fun keepsTheExistingReadOnlyAccessorAvailableToOtherClientCode() {
        val before = callback.dropLast(2) + """
            |    public static BakedModel currentCompassModel() { return bakedCompass; }
            |}
            |""".trimMargin()
        val consumer = """
            package orchard;
            import net.minecraft.client.resources.model.BakedModel;
            public final class ItemDisplay {
                public static BakedModel existingModel() { return OrchardModels.currentCompassModel(); }
            }
        """.trimIndent() + "\n"
        val c = put("src/main/java/orchard/ItemDisplay.java", consumer)
        val f = put(callbackPath, before)
        put(ownerPath, owner)
        put(assetPath, model)
        val p = configured()
        val a = p.analyze(root)
        assertEquals(3, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(before), Files.readString(f))
        assertEquals(consumer, Files.readString(c))
    }

    @Test
    fun permitsAnotherOwnedNamespaceAndCanonicalItemAsset() {
        val start = callback.replace("\"orchard\"", "\"cedar_grove\"")
            .replace("orchard:glimmer_compass", "cedar_grove:widgets/brass_key")
        val base = owner.replace("\"orchard\"", "\"cedar_grove\"").replace("\"glimmer_compass\"", "\"widgets/brass_key\"")
        val file = put(callbackPath, start)
        val source = put(ownerPath, base)
        val reversed = """{"textures":{"layer0":"minecraft:item/iron_ingot"},"parent":"minecraft:item/handheld"}""" + "\n"
        val asset = put("src/main/resources/assets/cedar_grove/models/item/widgets/brass_key.json", reversed)
        val pass = configured()
        val a = pass.analyze(root)
        assertEquals(3, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(start, Files.readString(file))
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(after(start), Files.readString(file))
        assertEquals(base, Files.readString(source))
        assertEquals(reversed, Files.readString(asset))
    }

    @Test
    fun leavesAKeyFromAnotherNamespace() =
        hold(callback.replace("orchard:glimmer_compass#inventory", "outside:glimmer_compass#inventory"))

    @Test
    fun leavesAWriteToTheRegistryMap() = hold(callback.replace("        bakedCompass = event.getModelRegistry().get(key);",
        "        bakedCompass = event.getModelRegistry().get(key);\n        event.getModelRegistry().put(key, bakedCompass);"))

    @Test
    fun leavesAnyUseOfTheHistoricalBakery() = hold(callback.replace("        bakedCompass =",
        "        event.getModelLoader();\n        bakedCompass ="))

    @Test
    fun leavesAnUnmaterializedLocalModel() = hold(callback, includeAsset = false)

    @Test
    fun leavesACompetingGeneratedAsset() {
        val shadow = assetPath.replace("src/main/resources/", "src/generated/resources/")
        val f = put(shadow, model.replace("iron_ingot", "gold_ingot"))
        hold(callback)
        assertEquals(model.replace("iron_ingot", "gold_ingot"), Files.readString(f))
    }

    @Test
    fun leavesACustomUnprovedModelLoader() {
        val alternate = model.replace("\"parent\":", "\"loader\": \"orchard:custom\",\n  \"parent\":")
        hold(callback, asset = alternate)
    }

    @Test
    fun leavesAnAdditionalManualConsumer() {
        val source = """
            package orchard;
            import net.minecraftforge.eventbus.api.IEventBus;
            public final class ManualModelWiring {
                public static void attach(IEventBus bus) {
                    bus.addListener(OrchardModels::captureCompassModel);
                }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/orchard/ManualModelWiring.java", source)
        hold(callback)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun leavesUnprovedHistoricalDeliveryRatherThanAddingAFlag() =
        hold(callback.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun leavesAnAuthoredTargetEventOwner() {
        val source = "package net.minecraftforge.client.event;\npublic class ModelEvent { public static class BakingCompleted {} }\n"
        val f = put("src/generated/java/net/minecraftforge/client/event/ModelEvent.java", source)
        hold(callback)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun ordinarySelectorDoesNotEnterClaimedOrSideRoutes() {
        assertNotNull(ForgeBakedModelReads.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeBakedModelReads.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeBakedModelReads.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(before: String): String = before
        .replace("import net.minecraftforge.client.event.ModelBakeEvent;", "import net.minecraftforge.client.event.ModelEvent;")
        .replace("captureCompassModel(ModelBakeEvent event)", "captureCompassModel(ModelEvent.BakingCompleted event)")
        .replace(".getModelRegistry()", ".getModels()")

    private fun hold(before: String, includeAsset: Boolean = true, asset: String = model) {
        val p = put(callbackPath, before)
        val own = put(ownerPath, owner)
        val file = if (includeAsset) put(assetPath, asset) else null
        val pass = configured()
        val a = pass.analyze(root)
        val b = pass.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$callbackPath: unproved read-only client MOD model bake callback; event left unchanged"), a.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(a.errors, b.errors)
        assertEquals(a.skipped, b.skipped)
        assertEquals(before, Files.readString(p))
        assertEquals(owner, Files.readString(own))
        if (file != null) assertEquals(asset, Files.readString(file))
    }

    private fun configured() = assertNotNull(ForgeBakedModelReads.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, text: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, text)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
