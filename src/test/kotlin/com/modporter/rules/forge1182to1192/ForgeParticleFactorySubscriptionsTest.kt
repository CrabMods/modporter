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

class ForgeParticleFactorySubscriptionsTest {
    @TempDir
    lateinit var root: Path

    private val listener = "src/main/java/orchard/OrchardParticleListeners.java"
    private val registry = "src/main/java/orchard/OrchardParticleRegistry.java"
    private val old = "ParticleFactoryRegisterEvent"
    private val next = "RegisterParticleProvidersEvent"
    private val oldSource = """
        package orchard;
        
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.particle.ParticleProvider;
        import net.minecraft.core.particles.SimpleParticleType;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        
        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class OrchardParticleListeners {
            private static final ParticleProvider<SimpleParticleType> DUST_FACTORY =
                (type, level, x, y, z, vx, vy, vz) -> null;
        
            @SubscribeEvent(receiveCanceled = true)
            public static void registerOrchardParticleFactories(ParticleFactoryRegisterEvent event) {
                Minecraft.getInstance().particleEngine.register(OrchardParticleRegistry.DUST.get(), DUST_FACTORY);
            }
        }
    """.trimIndent() + "\n"
    private val ownerSource = """
        package orchard;
        
        import net.minecraft.core.particles.ParticleType;
        import net.minecraft.core.particles.SimpleParticleType;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;
        
        @Mod("orchard")
        public final class OrchardParticleRegistry {
            private static final DeferredRegister<ParticleType<?>> PARTICLES =
                DeferredRegister.create(ForgeRegistries.PARTICLE_TYPES, "orchard");
        
            public static final RegistryObject<SimpleParticleType> DUST =
                PARTICLES.register("dust", () -> new SimpleParticleType(false));
        
            public OrchardParticleRegistry() {
                PARTICLES.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent() + "\n"
    private val callerSource = """
        package orchard;
        
        import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
        
        public final class AdditionalParticleBindings {
            public static void registerSecondPath(ParticleFactoryRegisterEvent event) {
                OrchardParticleListeners.registerOrchardParticleFactories(event);
            }
        }
    """.trimIndent() + "\n"
    private val sharedSource = """
        package orchard;
        
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.particle.ParticleProvider;
        import net.minecraft.core.particles.ParticleTypes;
        import net.minecraft.core.particles.SimpleParticleType;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ParticleFactoryRegisterEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        
        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
        public final class OrchardParticleListeners {
            private static final ParticleProvider<SimpleParticleType> DUST_FACTORY =
                (type, level, x, y, z, vx, vy, vz) -> null;
        
            @SubscribeEvent(receiveCanceled = true)
            public static void registerOrchardParticleFactories(ParticleFactoryRegisterEvent event) {
                Minecraft.getInstance().particleEngine.register(ParticleTypes.FLAME, DUST_FACTORY);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun movesOnlyImportAndTypeInThePublishedRoute() {
        put(listOf(listener to oldSource, registry to ownerSource))
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val context = context()
        val a = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(2, a.totalChanges)
        assertEquals(0, a.totalSkipped)
        assertEquals(0, a.totalErrors)
        assertEquals(oldSource, Files.readString(root.resolve(listener)))
        assertEquals(ownerSource, Files.readString(root.resolve(registry)))
        val p = MigrationEngine.run(root, context, options)
        assertEquals(2, p.totalChanges)
        assertEquals(0, p.totalSkipped)
        assertEquals(0, p.totalErrors)
        assertEquals(oldSource.replace(old, next), Files.readString(root.resolve(listener)))
        assertEquals(ownerSource, Files.readString(root.resolve(registry)))
    }

    @Test
    fun keepsBothStockRegistrationOverloadsInOrder() {
        val before = oldSource
            .replace("import net.minecraft.client.particle.ParticleProvider;",
                "import net.minecraft.client.particle.ParticleEngine;\nimport net.minecraft.client.particle.ParticleProvider;")
            .replace("    @SubscribeEvent", """
                    private static final ParticleEngine.SpriteParticleRegistration<SimpleParticleType> CHIPS_FACTORY =
                        sprites -> (type, level, x, y, z, vx, vy, vz) -> null;

                    @SubscribeEvent
            """.trimIndent().prependIndent("    "))
            .replace("register(OrchardParticleRegistry.DUST.get(), DUST_FACTORY);",
                "register(OrchardParticleRegistry.DUST.get(), DUST_FACTORY);\n" +
                    "        Minecraft.getInstance().particleEngine.register(OrchardParticleRegistry.CHIPS.get(), CHIPS_FACTORY);")
        val holders = ownerSource.replace("    public OrchardParticleRegistry()", """
                public static final RegistryObject<SimpleParticleType> CHIPS =
                    PARTICLES.register("chips", () -> new SimpleParticleType(false));

                public OrchardParticleRegistry()
        """.trimIndent().prependIndent("    "))
        edits(before, holders)
    }

    @Test
    fun keepsTheOrdinaryMdkResourceAndRunInputs() {
        put(listOf("build.gradle" to "sourceSets.main.resources { srcDir 'src/generated/resources' }\n" +
            "minecraft.runs.client.mods.orchard {\n    source sourceSets.main\n}\n"))
        edits(oldSource)
    }

    @Test
    fun holdsSharedRegistryKey() = hold(sharedSource)

    @Test
    fun holdsAdditionalCallbackInAnotherUnit() = hold(oldSource, extra = listOf(
        "src/main/java/orchard/AdditionalParticleBindings.java" to callerSource))

    @Test
    fun holdsAnExtraRegistrationOfTheSameParticle() = hold(oldSource, extra = listOf(
        "src/main/java/orchard/AdditionalFactory.java" to """
            package orchard;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.particle.ParticleProvider;
            import net.minecraft.core.particles.SimpleParticleType;
            final class AdditionalFactory {
                static void registerOtherFactory(ParticleProvider<SimpleParticleType> factory) {
                    Minecraft.getInstance().particleEngine.register(OrchardParticleRegistry.DUST.get(), factory);
                }
            }
        """.trimIndent() + "\n"))

    @Test
    fun holdsAMarkerWithoutTheAuthorsDeliveryFlag() =
        hold(oldSource.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun holdsTheForgeBusVariant() = hold(oldSource.replace("Bus.MOD", "Bus.FORGE"))

    @Test
    fun holdsTheServerSideVariant() = hold(oldSource.replace("Dist.CLIENT", "Dist.DEDICATED_SERVER"))

    @Test
    fun holdsTheDifferentNamespaces() = hold(oldSource, ownerSource.replace("\"orchard\"", "\"remote\""))

    @Test
    fun holdsARegistryWithDuplicateLocalKeys() = hold(oldSource, ownerSource.replace("    public OrchardParticleRegistry()", """
            public static final RegistryObject<SimpleParticleType> SECOND =
                PARTICLES.register("dust", () -> new SimpleParticleType(false));

            public OrchardParticleRegistry()
    """.trimIndent().prependIndent("    ")))

    @Test
    fun holdsAnyObservableUseOfTheEventObject() =
        hold(oldSource.replace("        Minecraft.getInstance()", "        event.isCanceled();\n        Minecraft.getInstance()"))

    @Test
    fun holdsAnUnverifiedJavaSourceLayout() = hold(oldSource, extra = listOf(
        "build.gradle" to "sourceSets.main.java.srcDir 'extraJava'\n"))

    @Test
    fun holdsAPublishedSameFqnFromAnotherSourceRoot() = hold(oldSource, extra = listOf(
        "src/generated/java/net/minecraftforge/client/event/ParticleFactoryRegisterEvent.java" to
            "package net.minecraftforge.client.event;\npublic final class ParticleFactoryRegisterEvent {}\n"))

    @Test
    fun selectionDoesNotEnterAClaimedOrOtherRoute() {
        assertNotNull(ForgeParticleFactorySubscriptions.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeParticleFactorySubscriptions.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeParticleFactorySubscriptions.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun put(files: List<Pair<String, String>>) {
        files.forEach { (path, text) ->
            val file = root.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
    }

    private fun edits(before: String, owner: String = ownerSource) {
        put(listOf(listener to before, registry to owner))
        val pass = assertNotNull(ForgeParticleFactorySubscriptions.select(context(), ForwardOutput(), claimed = false))
        val analyze = pass.analyze(root)
        assertEquals(2, analyze.changes.size)
        assertEquals(emptyList(), analyze.skipped)
        assertEquals(before, Files.readString(root.resolve(listener)))
        assertEquals(analyze.changes, pass.apply(root).changes)
        assertEquals(before.replace(old, next), Files.readString(root.resolve(listener)))
        assertEquals(owner, Files.readString(root.resolve(registry)))
    }

    private fun hold(source: String, owner: String = ownerSource, extra: List<Pair<String, String>> = emptyList()) {
        val all = listOf(listener to source, registry to owner) + extra
        put(all)
        val pass = assertNotNull(ForgeParticleFactorySubscriptions.select(context(), ForwardOutput(), claimed = false))
        for (r in listOf(pass.analyze(root), pass.apply(root))) {
            assertEquals(emptyList(), r.changes)
            assertEquals(listOf("$listener: unproved client MOD particle factory subscription; event left unchanged"), r.skipped)
        }
        all.forEach { (path, value) -> assertEquals(value, Files.readString(root.resolve(path))) }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true
    )
}
