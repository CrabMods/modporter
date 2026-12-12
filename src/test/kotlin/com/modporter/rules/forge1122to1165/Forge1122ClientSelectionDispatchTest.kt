package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A passive, client-only dispatch and its own exact callback must move together. */
class Forge1122ClientSelectionDispatchTest {
    @TempDir lateinit var root: Path
    private val contract get() = root.resolve("src/main/java/demo/api/Visible.java")
    private val listener get() = root.resolve("src/main/java/demo/client/Display.java")
    private val language get() = root.resolve("src/main/resources/assets/demo/lang/en_us.lang")
    private val converted get() = language.resolveSibling("en_us.json")
    private val declaration = """
        package demo.api;
        import net.minecraft.world.World;
        import net.minecraft.util.math.BlockPos;
        import net.minecraftforge.client.event.DrawBlockHighlightEvent;
        public interface Visible {
            boolean decide(World dimension, BlockPos pos, DrawBlockHighlightEvent in);
        }
    """.trimIndent()

    private val original = """
        package demo.client;
        import demo.api.Visible;
        import net.minecraft.block.Block;
        import net.minecraft.util.math.RayTraceResult;
        import net.minecraft.util.math.BlockPos;
        import net.minecraft.world.World;
        import net.minecraftforge.client.event.DrawBlockHighlightEvent;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        public class Display {
            @SubscribeEvent
            public void deliver(DrawBlockHighlightEvent e) {
                final RayTraceResult trace = e.getTarget();
                if (trace != null && trace.typeOfHit == RayTraceResult.Type.BLOCK) {
                    // e.getPlayer().world is deliberately retained here.
                    final World dimension = e.getPlayer().world;
                    final BlockPos pos = trace.getBlockPos();
                    final Block value = dimension.getBlockState(pos).getBlock();
                    if (value instanceof Visible) {
                        final boolean cancel = ((Visible)value).decide(dimension, pos, e);
                        e.setCanceled(cancel);
                    }
                }
            }
        }
    """.trimIndent()

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.API_ANNOTATIONS,
            Forge1122StableProducerPass.HIGHLIGHT_FORGE, Forge1122StableProducerPass.HIGHLIGHT_BUS,
            Forge1122StableProducerPass.HIT_NAMES, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER)
            .all { System.getenv(it) != null }, "Requires exact client, dedicated and compiler-name pins")
        listOf(contract, listener, language).forEach { Files.createDirectories(it.parent) }
        Files.writeString(contract, declaration)
        Files.writeString(listener, original)
        Files.writeString(language, "example=Visible\n")
    }

    private fun pass(mode: String = Forge1122StableProducerPass.DISPATCH_MODE) =
        Forge1122ProjectResourcesPass.combine(listOf(
            Forge1122StableProducerPass(mode), Forge1122ProjectLanguagesPass("closed")))

    private fun held(text: String, mode: String = Forge1122StableProducerPass.DISPATCH_MODE) {
        Files.writeString(listener, text)
        val refusal = pass(mode).apply(root)
        assertTrue(refusal.refusals.isNotEmpty() && refusal.changes.isEmpty(), refusal.toString())
        assertEquals(text, Files.readString(listener))
        assertEquals(declaration, Files.readString(contract))
        assertEquals("example=Visible\n", Files.readString(language))
        assertFalse(Files.exists(converted))
    }

    @Test fun atomicPairAndRepeatPreserveDeliveryOrder() {
        val before = pass().analyze(root)
        assertTrue(before.refusals.isEmpty(), before.refusals.toString())
        assertEquals(7, before.changes.count { it.file == listener })
        assertEquals(2, before.changes.count { it.file == contract })
        assertEquals(original, Files.readString(listener))
        assertEquals(declaration, Files.readString(contract))
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val output = Files.readString(listener)
        assertEquals(declaration.replace("DrawBlockHighlightEvent", "DrawHighlightEvent"),
            Files.readString(contract))
        val expected = original.replace("DrawBlockHighlightEvent", "DrawHighlightEvent")
            .replace("net.minecraftforge.fml.common.eventhandler.", "net.minecraftforge.eventbus.api.")
            .replace("trace != null", "trace instanceof net.minecraft.util.math.BlockRayTraceResult")
            .replace("trace.typeOfHit", "trace.getType()")
            .replace("final World dimension = e.getPlayer().world;",
                "final net.minecraft.entity.Entity modporterHighlightView = e.getInfo().getRenderViewEntity();\n" +
                    "            if (modporterHighlightView != null && !(modporterHighlightView instanceof " +
                    "net.minecraft.entity.player.PlayerEntity)) return;\n" +
                    "            final World dimension = modporterHighlightView.world;")
            .replace("trace.getBlockPos()", "((net.minecraft.util.math.BlockRayTraceResult)trace).getPos()")
        assertEquals(expected, output)
        assertTrue(Files.isRegularFile(converted))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
        assertEquals(output, Files.readString(listener))
    }

    @Test fun noImplicitUpgradeOfTheDeclarationProfile() {
        held(original, Forge1122StableProducerPass.DESCRIPTORS_MODE)
    }

    @Test fun eventAndGuardCannotChange() {
        for (text in listOf(
            original.replace("Type.BLOCK", "Type.MISS"),
            original.replace("trace != null &&", "trace != null &"),
            original.replace("!= null &&", "== null ||"),
            original.replace("trace.getBlockPos()", "trace.getBlockPos().down()"),
            original.replace("trace.typeOfHit", "e.getTarget().typeOfHit")
        )) held(text)
    }

    @Test fun noDifferentCallbackArgumentsOrCancellation() {
        for (text in listOf(
            original.replace("dimension, pos, e", "dimension, pos, null"),
            original.replace("dimension, pos, e", "null, pos, e"),
            original.replace("dimension, pos, e", "dimension, pos.up(), e"),
            original.replace("setCanceled(cancel)", "setCanceled(!cancel)"),
            original.replace("setCanceled(cancel)", "setCanceled(true)"),
            original.replace("e.setCanceled(cancel);", "if (cancel) e.setCanceled(true);")
        )) held(text)
    }

    @Test fun noImplicitServerRegistrationOrPolicyShift() {
        for (text in listOf(
            original.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"),
            original.replace("public void deliver", "public static void deliver"),
            original.replace("class Display {", "class Display { public Display() {}"),
            original.replace("public class Display", "@net.minecraftforge.fml.common.Mod.EventBusSubscriber public class Display"),
            original.replace("trace.getBlockPos()", "trace./*keep*/getBlockPos()")
        )) held(text)
    }

    @Test fun allCompanionsStayClosed() {
        val companion = listener.resolveSibling("Why.java")
        for (member in listOf(
            "Object installed = new Display();",
            "Class<?> installed = Display.class;",
            "void load() throws Exception { Class.forName(\"demo.client.Display\"); }",
            "java.util.function.Supplier<Object> installed = Display::new;"
        )) {
            val text = "package demo.client; class Why { $member }"
            Files.writeString(companion, text)
            held(original)
            assertEquals(text, Files.readString(companion))
        }
    }
}
