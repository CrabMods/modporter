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

class ForgeClientNameTagCallbacksTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/lantern/labels/LanternLabels.java"
    private val caller = "src/main/java/lantern/labels/LabelObservations.java"
    private val legacy = "net.minecraftforge.client.event.RenderNameplateEvent"
    private val rule = "forge-native-client-name-tag"
    private val mod = """
        package lantern.labels;

        import net.minecraftforge.fml.common.Mod;

        @Mod("lantern_labels")
        public final class LanternLabels {}
    """.trimIndent() + "\n"
    private val before = """
        package lantern.labels;

        import net.minecraft.network.chat.Component;
        import net.minecraftforge.client.event.RenderNameplateEvent;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.eventbus.api.Event;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "lantern_labels", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
        public final class LabelObservations {
            private static Component lastOriginal;
            private static int lastLight;

            @SubscribeEvent
            public static void observeLabel(RenderNameplateEvent event) {
                lastOriginal = event.getOriginalContent();
                lastLight = event.getPackedLight();
                if (event.getResult() == Event.Result.DEFAULT && event.getEntity().isInvisible()) {
                    event.setResult(Event.Result.DENY);
                } else if (event.getResult() == Event.Result.ALLOW) {
                    event.setContent(event.getContent());
                }
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheOriginalPayloadAndResultBranches() {
        val m = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(2, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    @Test
    fun previouslyExplicitTrueDeliveryIsKept() =
        positive(before.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"), 2)

    @Test
    fun previouslyExplicitFalseDeliveryIsKept() =
        positive(before.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = false)"), 2)

    @Test
    fun nativeEntityAndRenderInputsNeedNoNewGetterSpelling() =
        positive(before.replace("lastLight = event.getPackedLight();",
            "lastLight = event.getPackedLight();\n        var entity = event.getEntity();\n" +
                "        var renderer = event.getEntityRenderer();\n        var pose = event.getPoseStack();\n" +
                "        var buffer = event.getMultiBufferSource();\n        var partial = event.getPartialTick();"), 2)

    @Test
    fun existingServerOnlySubscriberCannotBecomeClientOnly() =
        hold(before.replace("Dist.CLIENT", "Dist.DEDICATED_SERVER"))

    @Test
    fun noImplicitClientScopeIsInvented() = hold(before.replace(", value = Dist.CLIENT", ""))

    @Test
    fun modBusDoesNotChangeToForgeBus() = hold(before.replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun aDeferredPayloadReferenceKeepsTheOriginalCallback() =
        hold(before.replace("lastOriginal = event.getOriginalContent();",
            "java.util.function.Supplier<Component> later = event::getOriginalContent;\n" +
                "        lastOriginal = later.get();"))

    @Test
    fun anEscapedReceiverDoesNotAllowAnImportOnlyRewrite() =
        hold(before.replace("lastOriginal = event.getOriginalContent();",
            "var saved = event;\n        lastOriginal = saved.getOriginalContent();"))

    @Test
    fun aCancelSetterIsNotTheNativeResultContract() =
        hold(before.replace("event.setResult(Event.Result.DENY);", "event.setCanceled(true);"))

    @Test
    fun separateManualAttachmentKeepsTheTypedCallbackAndItsUse() {
        val other = """
            package lantern.labels;
            import java.util.function.Consumer;
            import $legacy;
            final class OtherWiring {
                static final Consumer<RenderNameplateEvent> FORWARD = LabelObservations::observeLabel;
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/lantern/labels/OtherWiring.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun aGeneratedTargetOwnerIsNotTheForgeRendererEvent() {
        val other = "package net.minecraftforge.client.event;\npublic class RenderNameTagEvent {}\n"
        val f = put("src/generated/java/net/minecraftforge/client/event/RenderNameTagEvent.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun nativeInternalConstructorIsNotAnAuthoredMigrationSurface() {
        val other = """
            package lantern.labels;
            import $legacy;
            import java.util.function.Supplier;
            final class OtherConstruction {
                static Supplier<RenderNameplateEvent> factory() {
                    return () -> new RenderNameplateEvent(null, null, null, null, null, 0, 0F);
                }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/lantern/labels/OtherConstruction.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun fullyQualifiedOldTypeCannotAuthorizeTheDirectImportRewrite() =
        hold(before.replace("import $legacy;\n", "").replace("(RenderNameplateEvent event)", "($legacy event)"))

    @Test
    fun aPreexistingTargetSimpleNameCannotChangeItsBinding() {
        val text = before.replace("import $legacy;", "import $legacy;\nimport lantern.other.RenderNameTagEvent;")
        val other = "package lantern.other;\npublic class RenderNameTagEvent {}\n"
        val f = put("src/main/java/lantern/other/RenderNameTagEvent.java", other)
        hold(text)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun anUnrelatedForeignLeafIsNotAStockCandidate() {
        val text = before.replace(legacy, "lantern.other.RenderNameplateEvent")
        val f = put(caller, text)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryTargetedRoute() {
        assertNotNull(ForgeClientNameTagCallbacks.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeClientNameTagCallbacks.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeClientNameTagCallbacks.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun positive(text: String, count: Int) {
        val f = put(caller, text)
        put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(List(count) { rule }, a.acceptedMatches)
        assertEquals(emptyList(), a.skipped)
        assertEquals(text, Files.readString(f))
        assertEquals(a, pass.apply(root))
        assertEquals(after(text), Files.readString(f))
    }

    private fun after(text: String) = text.replace("RenderNameplateEvent", "RenderNameTagEvent")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock client name-tag subscriber; source retained"), a.skipped)
        assertEquals(a, pass.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeClientNameTagCallbacks.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
