package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RegistryCatalogNotificationTest {
    @TempDir lateinit var root: Path
    private val pass = ForgeRegistrySubscribers()

    private val before = """
        package orchard;

        import net.minecraft.world.item.alchemy.Potion;
        import net.minecraft.world.entity.ai.attributes.Attribute;
        import net.minecraft.core.particles.ParticleType;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class CatalogStatus {
            private static boolean potions, attributes, particles;

            @SubscribeEvent
            public static void observePotions(RegistryEvent.Register<Potion> event) {
                potions = true;
            }

            @SubscribeEvent
            public static void observeAttributes(RegistryEvent.Register<Attribute> event) {
                attributes = true;
            }

            @SubscribeEvent
            public static void observeParticles(RegistryEvent.Register<ParticleType<?>> event) {
                particles = true;
            }

            public static boolean ready() { return potions && attributes && particles; }
        }
    """.trimIndent()

    private val after = """
        package orchard;

        import net.minecraft.world.item.alchemy.Potion;
        import net.minecraft.world.entity.ai.attributes.Attribute;
        import net.minecraft.core.particles.ParticleType;

        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class CatalogStatus {
            private static boolean potions, attributes, particles;

            @SubscribeEvent
            public static void observePotions(net.minecraftforge.registries.RegisterEvent event) {
                if (event != null && !event.getRegistryKey().equals(net.minecraftforge.registries.ForgeRegistries.Keys.POTIONS)) return;
                potions = true;
            }

            @SubscribeEvent
            public static void observeAttributes(net.minecraftforge.registries.RegisterEvent event) {
                if (event != null && !event.getRegistryKey().equals(net.minecraftforge.registries.ForgeRegistries.Keys.ATTRIBUTES)) return;
                attributes = true;
            }

            @SubscribeEvent
            public static void observeParticles(net.minecraftforge.registries.RegisterEvent event) {
                if (event != null && !event.getRegistryKey().equals(net.minecraftforge.registries.ForgeRegistries.Keys.PARTICLE_TYPES)) return;
                particles = true;
            }

            public static boolean ready() { return potions && attributes && particles; }
        }
    """.trimIndent()

    private fun write(text: String, path: String = "src/main/java/orchard/CatalogStatus.java"): Path {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun retained(text: String) {
        val file = write(text)
        val preview = pass.analyze(root)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertEquals(0, preview.errorCount)
        assertEquals(1, preview.skipped.size)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(text, Files.readString(file))
    }

    @Test fun ordinaryRouteFiltersAllThreePayloadsAndPreservesBodies() {
        val file = write(before)
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(before, Files.readString(file))
        val applied = MigrationEngine.run(root, context, options)
        for (run in listOf(preview, applied)) {
            assertEquals(0, run.totalErrors)
            assertEquals(0, run.totalSkipped)
            assertEquals(3, run.totalChanges)
            val edits = run.passResults.flatMap { it.changes }
            assertEquals(listOf(15, 20, 25), edits.map { it.line })
            assertTrue(edits.all { it.ruleId == "forge-filtered-registry-subscriber" })
        }
        assertEquals(after, Files.readString(file))
        val repeated = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, repeated.totalChanges)
        assertEquals(0, repeated.totalSkipped)
        assertEquals(0, repeated.totalErrors)
    }

    @Test fun aSingleConsumerRetainsAllThreeOldSignatures() {
        retained(before.replace("particles = true;", "event.getRegistry().getValues();\n        particles = true;"))
        retained(before.replace("attributes = true;", "Object registry = event.getRegistry();"))
        retained(before.replace("potions = true;", "java.util.function.Supplier<?> source = event::getRegistry;"))
    }

    @Test fun concreteRawAndBoundedParticlesDoNotNameTheEntireRegistry() {
        for (shape in listOf("ParticleType", "ParticleType<T>", "ParticleType<? extends T>", "ParticleType<? super T>")) {
            retained(before.replace("ParticleType<?>", shape))
        }
    }

    @Test fun directNullCallsAndOriginalLineEndingsRemainIntact() {
        fun decorated(text: String) = text.replace("public static boolean ready()",
            "static void direct() { observePotions(null); observeAttributes(null); observeParticles(null); }\n\n" +
                "    public static boolean ready()")
            .replace("potions = true;", "potions = true; // original work")
            .replace("\n", "\r\n")
        val file = write(decorated(before))
        val preview = pass.analyze(root)
        assertEquals(3, preview.changeCount)
        assertEquals(preview, pass.apply(root))
        assertEquals(decorated(after), Files.readString(file))
    }

    @Test fun existingObserversKeepTheirOriginalSelectorInMixedFiles() {
        val alternatives = listOf(
            Triple("Item", "net.minecraft.world.item.Item", "ITEMS"),
            Triple("SoundEvent", "net.minecraft.sounds.SoundEvent", "SOUND_EVENTS")
        )
        for ((payload, fullName, key) in alternatives) {
            val original = before.replace("net.minecraft.world.item.alchemy.Potion", fullName)
                .replace("Register<Potion>", "Register<$payload>")
            val target = after.replace("net.minecraft.world.item.alchemy.Potion", fullName)
                .replace("!event.getRegistryKey().equals(net.minecraftforge.registries.ForgeRegistries.Keys.POTIONS)",
                    "event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.$key")
            val file = write(original)
            assertEquals(3, pass.apply(root).changeCount)
            assertEquals(target, Files.readString(file))
        }
    }

    @Test fun stockImportsAndAnUnambiguousModBusAreRequired() {
        for (owner in listOf("net.minecraft.world.item.alchemy.Potion", "net.minecraft.core.particles.ParticleType",
                "net.minecraft.world.entity.ai.attributes.Attribute")) {
            retained(before.replace(owner, "other." + owner.substringAfterLast('.')))
        }
        retained(before.replace("Bus.MOD", "Bus.FORGE"))
        retained(before.replace("static void observeAttributes", "void observeAttributes"))
        retained(before.replace("public static boolean ready()", "static void observePotions() {}\n    public static boolean ready()"))
        retained(before.replace("class CatalogStatus {", "class CatalogStatus extends Parent {"))
    }

    @Test fun generatedOwnersAndIncompleteCensusesHoldTheUnit() {
        val path = "src/generated/java/independent/Declaration.java"
        for (source in listOf(
            "package net.minecraft.world.item.alchemy; class Potion {}",
            "package net.minecraft.core.particles; class ParticleType<T> {}",
            "package net.minecraft.world.entity.ai.attributes; class Attribute {}",
            "package net.minecraftforge.registries; class ForgeRegistries {}",
            "class Incomplete {",
        )) {
            val other = write(source, path)
            retained(before)
            assertEquals(source, Files.readString(other))
        }
    }

    @Test fun unrelatedHomonymsDoNotBlockAStockNotification() {
        write("package other; class Potion {} class Attribute {} class ParticleType<T> {}",
            "src/generated/java/other/Types.java")
        val file = write(before)
        assertEquals(3, pass.apply(root).changeCount)
        assertEquals(after, Files.readString(file))
    }

    @Test fun fullyQualifiedSubscriptionPolicyIsNotExpanded() {
        val one = before.substringBefore("    @SubscribeEvent\n    public static void observeAttributes") + "}"
        retained(one.replace("import net.minecraftforge.eventbus.api.SubscribeEvent;", "")
            .replace("@SubscribeEvent", "@net.minecraftforge.eventbus.api.SubscribeEvent"))
    }
}
