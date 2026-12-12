package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ParticleSubscriberTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192ParticleSpriteProviders
    private val host = """
        package smoke;

        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

        @Mod(Host.ID)
        public final class Host {
            public static final String ID = "particleproof";

            public Host(FMLJavaModLoadingContext context) {
                Catalog.TYPES.register(context.getModEventBus());
                System.out.println("MP-SPRITE|CONSTRUCT");
            }
        }
    """.trimIndent()
    private val table = """
        package smoke;

        import net.minecraft.core.particles.ParticleType;
        import net.minecraft.core.particles.SimpleParticleType;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        public final class Catalog {
            public static final DeferredRegister<ParticleType<?>> TYPES =
                    DeferredRegister.create(ForgeRegistries.PARTICLE_TYPES, Host.ID);

            public static final RegistryObject<SimpleParticleType> WAVE =
                    TYPES.register("wave", () -> new SimpleParticleType(true));
            public static final RegistryObject<SimpleParticleType> CLOUD =
                    TYPES.register("cloud", () -> new SimpleParticleType(false));
        }
    """.trimIndent()
    private val hook = """
        package smoke.client;

        import smoke.Host;
        import smoke.Catalog;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.RegisterParticleProvidersEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod.EventBusSubscriber;

        @EventBusSubscriber(modid = Host.ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class ClientHooks {
            @SubscribeEvent
            public static void palettes(RegisterParticleProvidersEvent registration) {
                registration.registerSpriteSet(Catalog.WAVE.get(), ObservedProvider::new);
                registration.registerSpriteSet(Catalog.CLOUD.get(), /* exact callback */
                        set -> new ObservedProvider(set, Catalog.WAVE.get()));
            }
        }
    """.trimIndent()
    private val cast = "(net.minecraft.client.particle.ParticleEngine.SpriteParticleRegistration<net.minecraft.core.particles.SimpleParticleType>) "

    private fun write(path: String, text: String): Path {
        val p = root.resolve("src/$path")
        p.parent.createDirectories()
        p.writeText(text)
        return p
    }

    private fun project(body: String = hook, setup: String = host, types: String = table): Path {
        write("main/java/smoke/Host.java", setup)
        write("main/java/smoke/Catalog.java", types)
        return write("main/java/smoke/client/ClientHooks.java", body)
    }

    private fun holds(body: String = hook, setup: String = host, types: String = table) {
        val p = project(body, setup, types)
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isNotEmpty(), dry.toString())
        assertTrue(dry.changes.isEmpty())
        assertEquals(dry, pass.apply(root))
        assertEquals(body, p.readText())
    }

    @Test fun bindsTheExactSamForBothCtorAndLambdaAcrossReadOnlyPeerSets() {
        val more = "package smoke; class Control { String note = \"registerSpriteSet\"; }"
        val q = write("tests/java/smoke/Control.java", more)
        val body = hook.replace("\n", "\r\n").replace("        registration.", "\tregistration.")
        val p = project(body)
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changeCount)
        assertEquals(body, p.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(body.replace(".registerSpriteSet(", ".register(")
            .replace("ObservedProvider::new", cast + "ObservedProvider::new")
            .replace("set -> new", cast + "set -> new"), p.readText())
        assertEquals(more, q.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun doesNotInferAnAutomaticProducerFromParameterTypeOrNames() {
        for (body in listOf(
            hook.replace("Dist.CLIENT", "Dist.DEDICATED_SERVER"),
            hook.replace("EventBusSubscriber.Bus.MOD", "EventBusSubscriber.Bus.FORGE"),
            hook.replace("modid = Host.ID", "modid = Host.OTHER"),
            hook.replace("net.minecraftforge.api.distmarker.Dist;", "other.Dist;"),
            hook.replace("net.minecraftforge.eventbus.api.SubscribeEvent;", "other.SubscribeEvent;"),
            hook.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"),
            hook.replace("@SubscribeEvent", ""),
            hook.replace("public static void", "public void"),
            hook.replace("public static void", "private static void"),
            hook.replace("class ClientHooks {", "class ClientHooks extends Another {"),
            hook.replace("class ClientHooks {", "class ClientHooks<RegisterParticleProvidersEvent> {"),
            hook.replace("class ClientHooks {", "class ClientHooks { Object net;"),
            hook.replace("class ClientHooks {", "class ClientHooks { Object Catalog;"),
        )) holds(body)
        holds(setup = host.replace("@Mod(Host.ID)", "@Mod(\"elsewhere\")"))
        holds(setup = host.replace("static final String", "static String"))
    }

    @Test fun rejectsPartialRegistrationOrEventEscapeAsAWhole() {
        val second = "registration.registerSpriteSet(Catalog.CLOUD"
        for (body in listOf(
            hook.replace(second, "copy = registration; $second"),
            hook.replace(second, "registration = another(); $second"),
            hook.replace(second, "post(registration); $second"),
            hook.replace(second, "registration.registerSpecial(Catalog.CLOUD"),
            hook.replace(second, "registration.registerSprite(Catalog.CLOUD"),
            hook.replace("Catalog.CLOUD.get()", "factory().get()"),
            hook.replace("ObservedProvider::new", "holder::make"),
            hook.replace("set -> new", "set -> chosen ? alternate : new"),
            hook.replace("set, Catalog.WAVE.get()", "set, registration"),
            hook.replace("Catalog.WAVE.get(), ObservedProvider", "Catalog.WAVE.get(), event != null ? v : ObservedProvider"),
        )) holds(body)
    }

    @Test fun requiresActualSimpleParticleRegistryFields() {
        holds(types = table.replace("public static final RegistryObject", "public static RegistryObject"))
        holds(types = table.replace("RegistryObject<SimpleParticleType> WAVE", "RegistryObject<Other> WAVE"))
        holds(types = table.replace("net.minecraftforge.registries.RegistryObject;", "other.RegistryObject;"))
        holds(types = table.replace("net.minecraft.core.particles.SimpleParticleType;", "other.SimpleParticleType;"))
    }

    @Test fun closesDispatchOverEverySourceSetRatherThanJustSubscriberClass() {
        for (peer in listOf(
            "package smoke; class C { void f() { ClientHooks.palettes(forgeEvent); } }",
            "package smoke; class C { Object fn = ClientHooks::palettes; }",
            "package smoke; class C { void f() { bus.post(event); } }",
            "package smoke; class C extends RegisterParticleProvidersEvent {}",
            "package smoke; class C { Object f = new RegisterParticleProvidersEvent(engine) {}; }",
            "package smoke; class C extends Another { void register(Object a, Object b) {} }",
            "package smoke; class C extends ParticleEngine {}",
            "package net.minecraftforge.fml.common; class Mod {}",
            "package net.minecraftforge.client.event; class RegisterParticleProvidersEvent {}",
            "package net.minecraft.client.particle; class ParticleEngine {}",
            "package net.minecr\\u0061ft.client.particle; class ParticleEngine {}",
            "package net.minecraftforge.eventbus.api; @interface SubscribeEvent {}",
            "package smoke; class C { class Catalog {} }",
        )) {
            val p = write("other/java/smoke/Peer.java", peer)
            holds()
            assertEquals(peer, p.readText())
        }
    }

    @Test fun nonJavaAndUnprovedMixedFreshEventRemainHeld() {
        write("test/java/smoke/Peer.java",
            "package smoke; class C { void f() { new RegisterParticleProvidersEvent(e).registerSpriteSet(a,b); } }")
        holds()
        write("test/java/smoke/Peer.java", "package smoke; class C {}")
        write("test/kotlin/smoke/Calls.kt", "package smoke")
        holds()
    }

    @Test fun onlyAFreshUnrelatedEventWithADirectNonModOwnerIsDisjoint() {
        val sender = "package smoke; class Post { void emit() { net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new smoke.Other(1)); } }"
        val declaration = "package smoke; import net.minecraftforge.eventbus.api.Event; public final class Other extends Event { public Other(int n) {} }"
        val p = write("main/java/smoke/Post.java", sender)
        val q = write("main/java/smoke/Other.java", declaration)
        project()
        assertEquals(2, pass.apply(root).changeCount)
        assertEquals(sender, p.readText())
        assertEquals(declaration, q.readText())
        for (other in listOf(
            declaration.replace("final class", "class"),
            declaration.replace("extends Event", "extends Foreign"),
            declaration.replace("extends Event", "extends RegisterParticleProvidersEvent"),
            declaration.replace("net.minecraftforge.eventbus.api.Event", "foreign.Event"),
            declaration.replace("extends Event", "extends Event implements IModBusEvent"),
        )) {
            q.writeText(other)
            holds()
        }
        q.writeText(declaration)
        for (unproved in listOf(
            sender.replace("new smoke.Other(1)", "foreign()"),
            sender.replace("new smoke.Other(1)", "new smoke.Other(1) {}"),
            sender.replace("net.minecraftforge.common.MinecraftForge.EVENT_BUS", "bus"),
            sender.replace("class Post {", "class Post { Object net;"),
        )) {
            p.writeText(unproved)
            holds()
        }
    }
}
