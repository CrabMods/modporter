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

class ForgeBlockColorSubscriptionsTest {
    @TempDir
    lateinit var root: Path

    private val ownerPath = "src/main/java/orchard/OrchardBlocks.java"
    private val callbackPath = "src/main/java/orchard/OrchardPalette.java"
    private val owner = """
        package orchard;

        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.state.BlockBehaviour;
        import net.minecraft.world.level.material.Material;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        @Mod("orchard")
        public final class OrchardBlocks {
            private static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "orchard");
            public static final RegistryObject<Block> PALE_LEAVES =
                BLOCKS.register("pale_leaves", () -> new Block(BlockBehaviour.Properties.of(Material.LEAVES)));

            public OrchardBlocks() {
                BLOCKS.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent() + "\n"
    private val listener = """
        package orchard;

        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ColorHandlerEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class OrchardPalette {
            private OrchardPalette() {}

            @SubscribeEvent(receiveCanceled = true)
            public static void bindBlockColors(ColorHandlerEvent.Block event) {
                event.getBlockColors().register((state, world, pos, tint) -> tint == 0 ? 0x74945a : 0xffffff,
                    OrchardBlocks.PALE_LEAVES.get());
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryRouteOnlyRenamesTheOwnerTypeOfItsExistingBlockColorEvent() {
        val registration = put(ownerPath, owner)
        val callback = put(callbackPath, listener)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(listener, Files.readString(callback))
        assertEquals(owner, Files.readString(registration))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(2, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(listener.replace("ColorHandlerEvent", "RegisterColorHandlersEvent"), Files.readString(callback))
        assertEquals(owner, Files.readString(registration))
    }

    @Test
    fun matchesAnotherNamespaceKeyAndCallbackWithoutChangingLambda() {
        val altOwner = owner.replace("\"orchard\"", "\"cedar_grove\"")
            .replace("PALE_LEAVES", "FROSTWOOD").replace("\"pale_leaves\"", "\"frostwood\"")
        val altListener = listener.replace("\"orchard\"", "\"cedar_grove\"").replace("PALE_LEAVES", "FROSTWOOD")
            .replace("bindBlockColors", "bindFrostwood").replace("Dist.CLIENT)", "{Dist.CLIENT})")
        val src = put(callbackPath, altListener)
        put(ownerPath, altOwner)
        val pass = configured()
        val a = pass.analyze(root)
        assertEquals(2, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(altListener.replace("ColorHandlerEvent", "RegisterColorHandlersEvent"), Files.readString(src))
        assertEquals(altOwner, Files.readString(root.resolve(ownerPath)))
    }

    @Test
    fun keepsABlockOwnedByAnotherRegistry() = hold(listener.replace(
        "import net.minecraftforge.api.distmarker.Dist;",
        "import net.minecraft.world.level.block.Blocks;\nimport net.minecraftforge.api.distmarker.Dist;"
    ).replace("OrchardBlocks.PALE_LEAVES.get()", "Blocks.GRASS_BLOCK"))

    @Test
    fun keepsAnUnverifiedCanceledDeliveryFlag() =
        hold(listener.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun keepsTheWrongBus() = hold(listener.replace("Bus.MOD", "Bus.FORGE"))

    @Test
    fun keepsUnprovedPhysicalSide() = hold(listener.replace("value = Dist.CLIENT", "value = Dist.DEDICATED_SERVER"))

    @Test
    fun keepsAVariableRegistryNamespace() = hold(listener, owner.replace(
        "private static final DeferredRegister<Block> BLOCKS",
        "private static final String NAMESPACE = \"orchard\";\n    private static final DeferredRegister<Block> BLOCKS"
    ).replace("ForgeRegistries.BLOCKS, \"orchard\"", "ForgeRegistries.BLOCKS, NAMESPACE"))

    @Test
    fun keepsManualRegistrationInAnotherUnit() = withExtraBinding("OrchardPalette::bindBlockColors")

    @Test
    fun keepsManualLambdaRegistrationInAnotherUnit() =
        withExtraBinding("(net.minecraftforge.client.event.ColorHandlerEvent.Block event) -> OrchardPalette.bindBlockColors(event)")

    @Test
    fun keepsAnotherUseOfTheColorEvent() = hold(listener.replace(
        "        event.getBlockColors()", "        if (event.isCancelable()) return;\n        event.getBlockColors()"
    ))

    @Test
    fun keepsAnAuthoredSameFqnTarget() {
        val fqn = "src/generated/java/net/minecraftforge/client/event/RegisterColorHandlersEvent.java"
        val authored = "package net.minecraftforge.client.event;\npublic class RegisterColorHandlersEvent { public class Block {} }\n"
        put(fqn, authored)
        hold(listener)
        assertEquals(authored, Files.readString(root.resolve(fqn)))
    }

    @Test
    fun keepsAnOwnerOnlyInAnUnverifiedGeneratedRoot() {
        val source = put("src/generated/java/orchard/OrchardBlocks.java", owner)
        hold(listener, registration = null)
        assertEquals(owner, Files.readString(source))
    }

    @Test
    fun itemOnlyDoesNotEnterTheBlockRule() {
        val input = listener.replace("ColorHandlerEvent.Block", "ColorHandlerEvent.Item")
        val callback = put(callbackPath, input)
        put(ownerPath, owner)
        val a = configured().analyze(root)
        val p = configured().apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, p.changes)
        assertEquals(a.skipped, p.skipped)
        assertEquals(input, Files.readString(callback))
    }

    @Test
    fun mainRuleDoesNotEnterClaimedOrSideRoutes() {
        assertNotNull(ForgeBlockColorSubscriptions.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeBlockColorSubscriptions.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeBlockColorSubscriptions.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun withExtraBinding(extra: String) {
        val input = """
            package orchard;
            import net.minecraftforge.eventbus.api.IEventBus;
            public final class OtherClientBinding {
                public static void attach(IEventBus bus) {
                    bus.addListener($extra);
                }
            }
        """.trimIndent() + "\n"
        val source = put("src/main/java/orchard/OtherClientBinding.java", input)
        hold(listener)
        assertEquals(input, Files.readString(source))
    }

    private fun configured() = assertNotNull(ForgeBlockColorSubscriptions.select(context(), ForwardOutput(), claimed = false))

    private fun hold(input: String, registration: String? = owner) {
        val src = put(callbackPath, input)
        if (registration != null) put(ownerPath, registration)
        val pass = configured()
        val a = pass.analyze(root)
        val p = pass.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$callbackPath: unproved client MOD block color subscription; event left unchanged"), a.skipped)
        assertEquals(a.changes, p.changes)
        assertEquals(a.skipped, p.skipped)
        assertEquals(a.errors, p.errors)
        assertEquals(input, Files.readString(src))
        if (registration != null) assertEquals(registration, Files.readString(root.resolve(ownerPath)))
    }

    private fun put(path: String, text: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, text)
    }

    private fun context(source: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", source), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
