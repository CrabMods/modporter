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

    private val memberHook = hook
        .replace("@EventBusSubscriber(", "public final class ClientHooks {\n@EventBusSubscriber(")
        .replace("public final class ClientHooks {\n    @SubscribeEvent",
            "public static final class Sprites {\n    @SubscribeEvent") + "\n}"

    @Test fun bindsTheAnnotatedMemberRatherThanTheEnclosingClass() {
        val p = project(memberHook)
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changeCount)
        assertEquals(memberHook, p.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(memberHook.replace(".registerSpriteSet(", ".register(")
            .replace("ObservedProvider::new", cast + "ObservedProvider::new")
            .replace("set -> new", cast + "set -> new"), p.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun resolvesOnlyTheMembersTableByPackage() {
        val body = memberHook.replace("import smoke.Catalog;\n", "")
            .replace("import net.minecraftforge.fml.common.Mod.EventBusSubscriber;",
                "import net.minecraftforge.fml.common.Mod;")
            .replace("EventBusSubscriber", "Mod.EventBusSubscriber")
            .replace("Sprites", "Providers").replace("palettes", "registerProviders")
        val types = table.replace("package smoke;", "package smoke.client;\nimport smoke.Host;")
        val setup = host.replace("package smoke;", "package smoke;\nimport smoke.client.Catalog;")
        val p = write("main/java/smoke/client/ClientHooks.java", body)
        val q = write("main/java/smoke/client/Catalog.java", types)
        val h = write("main/java/smoke/Host.java", setup.replace("smoke.client.Catalog;", "smoke.client.*;"))
        val wild = pass.analyze(root)
        assertTrue(wild.errors.isNotEmpty() && wild.changes.isEmpty(), wild.toString())
        assertEquals(wild, pass.apply(root))
        assertEquals(body, p.readText())
        h.writeText(setup)
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changeCount)
        assertEquals(body, p.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(2, p.readText().split(cast).size - 1)
        assertEquals(types, q.readText())
        assertEquals(setup, h.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun requiresAClosedMemberAndEnclosingScope() {
        for (body in listOf(
            memberHook.replace("static final class Sprites", "final class Sprites"),
            memberHook.replace("class Sprites {", "class Sprites<T> {"),
            memberHook.replace("class Sprites {", "class Sprites extends Another {"),
            memberHook.replace("class Sprites {", "class Sprites { static void extra() {}"),
            memberHook.replace("class ClientHooks {", "class ClientHooks extends Parent {"),
            memberHook.replace("class ClientHooks {", "class ClientHooks { static Object Catalog;"),
            memberHook.replace("class ClientHooks {", "class ClientHooks { static Object net;"),
            memberHook.replace("class ClientHooks {", "class ClientHooks { static class Extra {}"),
            memberHook.replace("class ClientHooks {", "class ClientHooks { static { setup(); }"),
            memberHook.replace("public final class ClientHooks", "@Deprecated public final class ClientHooks"),
            memberHook.replace("Bus.MOD", "Bus.FORGE"),
            memberHook.replace("import smoke.Catalog;", "import smoke.*;"),
            memberHook.replace("import smoke.Catalog;", "import other.Catalog;"),
            memberHook.replace("import smoke.Catalog;", ""),
        )) holds(body)
    }

    @Test fun aConflictingBinaryNameCannotBeAnIndependentSubscriber() {
        val clashing = "package smoke.client; class ClientHooks\$Sprites {}"
        write("test/java/smoke/client/Clash.java", clashing)
        holds(memberHook)
    }

    @Test fun aMemberDispatchOrAnUnrelatedPostIsNotAnAutomaticBinding() {
        val peer = write("test/java/smoke/client/Other.java",
            "package smoke.client; class Other { void run() { ClientHooks.Sprites.palettes(event); } }")
        holds(memberHook)
        peer.writeText("package smoke.client; class Other { void run() { bus.post(event); } }")
        holds(memberHook)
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

    @Test fun aBoundEventReferenceHoldsTheWholeFactoryGroup() {
        for (ref in listOf("registration::hashCode", "registration /* event */ ::hashCode",
            "registration.supplier::get", "(registration)::hashCode")) {
            holds(hook.replace("set, Catalog.WAVE.get()", "set, $ref"))
        }
        val other = hook.replace("registration", "callback")
        holds(other.replace("set, Catalog.WAVE.get()", "set, callback::hashCode"))
    }

    @Test fun aConstructorTypeOrSelectedNameIsNotAnEventCapture() {
        write("main/java/smoke/client/registration.java", "package smoke.client; final class registration {}")
        for (ref in listOf("registration::new", "Provider::registration", "Provider.registration::get")) {
            val body = hook.replace("set, Catalog.WAVE.get()", "set, $ref")
            val target = project(body)
            val dry = pass.analyze(root)
            assertTrue(dry.errors.isEmpty(), dry.toString())
            assertEquals(2, dry.changeCount)
            assertEquals(dry, pass.apply(root))
            assertEquals(body.replace(".registerSpriteSet(", ".register(")
                .replace("ObservedProvider::new", cast + "ObservedProvider::new")
                .replace("set -> new", cast + "set -> new"), target.readText())
        }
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

    private val direct = "Minecraft.getInstance().particleEngine.register(Catalog.WAVE.get(), ObservedProvider::new);"
    private val qualified = hook.replace("import net.minecraftforge.fml.common.Mod.EventBusSubscriber;",
        "import net.minecraftforge.fml.common.Mod;\nimport net.minecraft.client.Minecraft;")
        .replace("@EventBusSubscriber(", "@Mod.EventBusSubscriber(")
        .replace(" = EventBusSubscriber.Bus.MOD", " = Mod.EventBusSubscriber.Bus.MOD")
        .replace("registration.registerSpriteSet(Catalog.WAVE", "$direct\n        registration.registerSpriteSet(Catalog.WAVE")
    private val other = """
        public static void echo(RegisterParticleProvidersEvent value) {
            value.registerSpriteSet(Catalog.CLOUD.get(), ObservedProvider::new);
        }
    """.trimIndent()
    private val split = qualified.substringBeforeLast("}") + "\n" + other.prependIndent("    ") + "\n}"
    private val splitHost = host.substringBeforeLast("}").replace("package smoke;", """
        package smoke;
        import smoke.client.ClientHooks;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
    """.trimIndent()) + """
            @Mod.EventBusSubscriber(modid = ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
            public static class ClientInit {
                @SubscribeEvent
                public static void ready(FMLClientSetupEvent init) {
                    MinecraftForge.EVENT_BUS.addListener(ClientHooks::echo);
                }
            }
        }
    """.trimIndent()

    private fun witness(declaration: String = "package other; public final class Catalog {}"): Path {
        write("extra/sub/settings.gradle", "")
        write("extra/sub/build.gradle", "")
        return write("extra/sub/src/main/java/other/Catalog.java", declaration)
    }

    @Test fun bindsNestedModAnnotationAndPreservesExactEnginePrefix() {
        val p = project(qualified)
        val before = pass.analyze(root)
        assertTrue(before.errors.isEmpty(), before.toString())
        assertEquals(2, before.changeCount)
        assertEquals(qualified, p.readText())
        assertEquals(before, pass.apply(root))
        assertTrue(p.readText().contains(direct))
        assertEquals(2, p.readText().split(cast).size - 1)
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun automaticAndGlobalListenerHaveDifferentReceiverProofs() {
        val peer = witness()
        val p = project(split, splitHost)
        val dry = pass.analyze(root)
        assertEquals(split, p.readText())
        assertEquals(2, dry.changeCount, dry.toString())
        assertEquals(1, dry.errors.size)
        assertTrue(dry.errors.single().contains("externally supplied"))
        assertEquals(dry, pass.apply(root))
        assertEquals("package other; public final class Catalog {}", peer.readText())
        assertEquals(splitHost, root.resolve("src/main/java/smoke/Host.java").readText())
        val code = p.readText()
        assertTrue(code.contains(direct))
        assertTrue(code.endsWith(other.prependIndent("    ") + "\n}"))
        assertEquals(2, code.split(cast).size - 1)
        val again = pass.apply(root)
        assertEquals(0, again.changeCount)
        assertEquals(dry.errors, again.errors)
        assertEquals(code, p.readText())
    }

    @Test fun keepsManualOnlyAndUnknownListenerBindingsHeld() {
        val manual = split.substringBefore("@SubscribeEvent") + other + "\n}"
        holds(body = manual, setup = splitHost)
        for (owner in listOf(
            host,
            splitHost.replace("MinecraftForge.EVENT_BUS", "someBus"),
            splitHost.replace("ClientHooks::echo", "ClientHooks::palettes"),
            splitHost.replace("ClientHooks::echo", "Other::echo"),
            splitHost.replace("net.minecraftforge.common.MinecraftForge", "unknown.MinecraftForge"),
            splitHost.replace("FMLClientSetupEvent init", "DifferentEvent init"),
            splitHost.replace("smoke.client.ClientHooks", "another.ClientHooks"),
            splitHost.replace("public static class ClientInit {", "public static class ClientInit { static Object ClientHooks;"),
            splitHost.replace("Mod.EventBusSubscriber.Bus.MOD", "Mod.EventBusSubscriber.Bus.FORGE"),
            splitHost.replace("@SubscribeEvent", ""),
            splitHost.replace("ClientHooks::echo);", "ClientHooks::echo); bus.addListener(ClientHooks::echo);"),
        )) holds(split, owner)
    }

    @Test fun onlyEventIndependentPrefixAndNonEscapingCallsArePartitioned() {
        for (body in listOf(
            split.replace("Mod.EventBusSubscriber.Bus.MOD", "Mod.EventBusSubscriber.Bus.FORGE"),
            split.replace("net.minecraftforge.fml.common.Mod;", "other.Mod;"),
            split.replace("import net.minecraft.client.Minecraft;", "import foreign.Minecraft;"),
            split.replace("Minecraft.getInstance()", "other.getInstance()"),
            split.replace(direct, "$direct observe(registration);"),
            split.replace(direct, direct.replace("Catalog.WAVE.get()", "registration.get()")),
            split.replace(direct, direct.replace("ObservedProvider::new", "registration::make")),
            split.replace("public static void echo", "@SubscribeEvent public static void echo"),
            split.replace("value.registerSpriteSet", "palettes(value); value.registerSpriteSet"),
            split.replace("value.registerSpriteSet", "value = other; value.registerSpriteSet"),
            split.replace("registration.registerSpriteSet", "echo(registration); registration.registerSpriteSet"),
            split.replace("public final class ClientHooks {", "public final class ClientHooks { static Object Minecraft;"),
        )) holds(body, splitHost)
    }

    @Test fun nestedEventParameterIsNotASecondProducerUnlessItEscapes() {
        val passive = """
            package other;
            import net.minecraftforge.client.event.RegisterParticleProvidersEvent;
            public final class Catalog {
                public static void first(RegisterParticleProvidersEvent ignored) {
                    touch();
                }
            }
        """.trimIndent()
        val q = witness(passive)
        val p = project(split, splitHost)
        assertEquals(2, pass.analyze(root).changeCount)
        assertEquals(split, p.readText())
        for (peer in listOf(
            passive.replace("touch();", "touch(ignored);"),
            passive.replace("touch();", "Object ref = ignored::register;"),
            passive.replace("touch();", "new RegisterParticleProvidersEvent(engine);"),
            passive.replace("touch();", "bus.post(other);"),
            passive.replace("touch();", "Object use = ClientHooks::echo;"),
            passive.replace("package other;", "package smoke;"),
            passive.replace("class Catalog", "class Catalog extends ParticleEngine"),
        )) {
            q.writeText(peer)
            holds(split, splitHost)
            assertEquals(peer, q.readText())
        }
    }

    @Test fun flowScopedBindingMustNotHideTheSdkOrItsListenerOwner() {
        val peer = witness()
        val field = """
            public static volatile Object selected;
            public static final class Alternative {
                public final net.minecraftforge.eventbus.api.IEventBus EVENT_BUS;
                public Alternative(net.minecraftforge.eventbus.api.IEventBus bus) {
                    this.EVENT_BUS = bus;
                }
            }
        """.trimIndent()
        val setup = splitHost
            .replace("@Mod.EventBusSubscriber(", field + "\n    @Mod.EventBusSubscriber(")
            .replace("MinecraftForge.EVENT_BUS.addListener", """
                if (!(selected instanceof Alternative localBus)) return;
                MinecraftForge.EVENT_BUS.addListener
            """.trimIndent())
        // This is flow-scoped, not a VariableDeclarator. After the early
        // return, a binding of the same name wins over the import.
        for (name in listOf("MinecraftForge", "ClientHooks"))
            holds(split, setup.replace("Alternative localBus", "Alternative $name"))
        val entry = project(split, setup)
        val dry = pass.analyze(root)
        assertEquals(2, dry.changeCount, dry.toString())
        assertEquals(1, dry.errors.size)
        assertEquals(split, entry.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(setup, root.resolve("src/main/java/smoke/Host.java").readText())
        assertEquals("package other; public final class Catalog {}", peer.readText())
        assertEquals(2, entry.readText().split(cast).size - 1)
    }

    private val constants = """
        package smoke;
        public final class Host {
            public static final String ID = "particleproof";
        }
    """.trimIndent()

    private val mod = """
        package boot;
        import smoke.Host;
        import net.minecraftforge.fml.common.Mod;
        @Mod(Host.ID)
        public final class Boot {}
    """.trimIndent()

    private val projected = hook.replace("import smoke.Host;", """import smoke.Host;
        import smoke.ambient.*;
        import static smoke.Catalog.WAVE;""").replace(
        "class ClientHooks {", "class ClientHooks {\n    static Runnable other() { return new Runnable() { public void run() {} }; }"
    )

    private fun graph(entry: String = mod) {
        write("main/java/boot/Boot.java", entry)
        write("main/java/smoke/ambient/Brush.java", "package smoke.ambient; public class Brush {}")
    }

    private fun converts(body: String = projected) {
        val path = project(body, constants)
        val expected = body.replace(".registerSpriteSet(", ".register(")
            .replace("ObservedProvider::new", cast + "ObservedProvider::new")
            .replace("set -> new", cast + "set -> new")
        val dry = pass.analyze(root)
        assertEquals(2, dry.changeCount, dry.toString())
        assertTrue(dry.errors.isEmpty())
        assertEquals(body, path.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(expected, path.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    private fun posting(body: String, imports: String = "") {
        write("main/java/smoke/Post.java", "package smoke;\n$imports\npublic final class Post { public void emit() { $body } }")
    }

    private val publish = "net.minecraftforge.common.MinecraftForge.EVENT_BUS.post"
    private val renderEvent = "net.minecraftforge.client.event.RenderLivingEvent"
    private val spawnEvent = "net.minecraftforge.event.entity.living.BabyEntitySpawnEvent"
    private val preparation = "final $spawnEvent created = new $spawnEvent(a, b, c);"
    private val broadcast = "final boolean accepted = $publish(created);"

    @Test fun explicitConstantOwnerAndSingleEntryPoint() {
        graph()
        converts(hook)
    }

    @Test fun separateHostRetainsImportsAndUnrelatedAnonymousMembers() {
        graph()
        converts()
    }

    @Test fun nestedModQualifierAndDirectFactory() {
        graph()
        converts(projected.replace("Mod.EventBusSubscriber;", "Mod;")
            .replace("@EventBusSubscriber(", "@Mod.EventBusSubscriber(")
            .replace("EventBusSubscriber.Bus.MOD", "Mod.EventBusSubscriber.Bus.MOD"))
    }

    @Test fun anUnownedStringConstantIsNotAMod() {
        holds(hook, constants)
    }

    @Test fun theValueAloneDoesNotWitnessTheConstant() {
        graph(mod.replace("Host.ID", "\"particleproof\""))
        holds(hook, constants)
    }

    @Test fun aSecondModBreaksTheProof() {
        graph()
        write("main/java/boot/Again.java", mod.replace("Boot", "Again"))
        holds(projected, constants)
    }

    @Test fun aSecondKeyWithTheSameTextIsStillAnotherSymbol() {
        graph(mod.replace("Host.ID", "Host.ALT"))
        holds(projected, constants.replace("class Host {", "class Host { public static final String ALT = ID;"))
    }

    @Test fun modOwnerMustUseTheRightImport() {
        graph(mod.replace("import smoke.Host;", "import other.Host;"))
        holds(projected, constants)
    }

    @Test fun entryPointMustNotInheritAnIdOwner() {
        graph(mod.replace("class Boot {}", "class Boot extends Parent {}"))
        holds(projected, constants)
    }

    @Test fun aProjectStringOwnerIsNotThePlatformType() {
        graph()
        write("main/java/smoke/String.java", "package smoke; public class String {}")
        holds(projected, constants)
    }

    @Test fun aSeparateHolderNeedsLiteralMetadata() {
        graph()
        holds(projected, constants.replace("\"particleproof\"", "id()"))
    }

    @Test fun referencesWithoutProjectPackageWitnessesStayHeld() {
        graph()
        holds(projected.replace("ambient.*", "unknown.*"), constants)
    }

    @Test fun singleStaticImportMustBeUnrelatedAndClosed() {
        graph()
        holds(projected.replace("Catalog.WAVE;", "Catalog.*;"), constants)
    }

    @Test fun anImportedFieldMayNotRebindTheTable() {
        graph()
        holds(projected.replace("Catalog.WAVE;", "Catalog.Catalog;"), constants,
            table.replace("class Catalog {", "class Catalog { public static final Object Catalog = null;"))
    }

    @Test fun aPackageNetWouldCaptureTheInsertedCast() {
        graph()
        write("main/java/smoke/ambient/net.java","package smoke.ambient; public class net {}")
        holds(projected, constants)
    }

    @Test fun manualModCallbackInvocationRemainsUnproved() {
        graph()
        posting("ClientHooks.palettes(event);")
        holds(projected, constants)
    }

    @Test fun freshPreAndPostStayDisjoint() {
        graph()
        posting("$publish(new $renderEvent.Pre<>(a,b,c,d,e,f)); $publish(new $renderEvent.Post<>(a,b,c,d,e,f));")
        converts()
    }

    @Test fun oneFinalLocalCanHoldADifferentFreshEvent() {
        graph()
        posting("$preparation $broadcast", "import java.util.*;")
        converts()
    }

    @Test fun aDifferentBusIsNotProofOfTheForgeHook() {
        graph()
        posting("$preparation $broadcast".replace("net.minecraftforge.common.MinecraftForge", "Other"))
        holds(projected, constants)
    }

    @Test fun noInterveningPostDataflow() {
        graph()
        posting("$preparation observe(created); $broadcast")
        holds(projected, constants)
    }

    @Test fun noUnknownSenderEvenWithDeclaredType() {
        graph()
        posting("final $spawnEvent created = acquire(); $broadcast")
        holds(projected, constants)
    }

    @Test fun unboundOrReassignableLocalRemainsHeld() {
        graph()
        posting("${preparation.removePrefix("final ")} $broadcast")
        holds(projected, constants)
    }

    @Test fun unprovedImportsMustNotCaptureTheBus() {
        graph()
        posting("$preparation $broadcast", "import other.*;")
        holds(projected, constants)
    }

    @Test fun postMayNotBeAnAnonymousSubtype() {
        graph()
        posting("$publish(new $renderEvent.Pre<>(a,b,c,d,e,f) {});")
        holds(projected, constants)
    }

    @Test fun aParticlePublicationDoesNotQualifyAsDisjoint() {
        graph()
        posting("$publish(new net.minecraftforge.client.event.RegisterParticleProvidersEvent(engine));")
        holds(projected, constants)
    }

    @Test fun manualReferenceInUnrelatedBodyHoldsTheAutomaticGroup() {
        graph()
        posting("register(ClientHooks::palettes);")
        holds(projected, constants)
    }

    @Test fun aBinaryNameCanReplaceTheNativeRegistrationInterface() {
        graph()
        write("main/java/net/minecraft/client/particle/ParticleEngine\$SpriteParticleRegistration.java",
            "package net.minecraft.client.particle; public interface ParticleEngine\$SpriteParticleRegistration {}")
        holds(projected, constants)
    }

    @Test fun aBinaryEventBusOwnerIsNotDisjoint() {
        graph()
        write("main/java/net/minecraftforge/client/event/RenderLivingEvent\$Pre.java",
            "package net.minecraftforge.client.event; public class RenderLivingEvent\$Pre {}")
        posting("$publish(new $renderEvent.Pre<>(a,b,c,d,e,f));")
        holds(projected, constants)
    }
}
