package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeMappingImportOwnerTest {
    private val subscriber = Path.of("src/main/java/meadow/direct/Orchard.java")
    private val names = subscriber.resolveSibling("RegistryNames.java")
    private val holder = """
        package meadow.direct;

        import net.minecraft.core.Registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.world.item.Item;

        public final class RegistryNames {
            public static Holder ForgeRegistries;
            public static Holder OtherRegistries;

            public static final class Holder {
                public Holder Keys;
                public ResourceKey<Registry<Item>> ITEMS;
            }
        }
    """.trimIndent() + "\n"

    private fun fixture(root: Path, member: String): String {
        val source = """
            package meadow.direct;

            import static meadow.direct.RegistryNames.$member;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.ForgeRegistries;

            @Mod.EventBusSubscriber(modid = "meadow", bus = Mod.EventBusSubscriber.Bus.FORGE)
            public final class Orchard {
                @SubscribeEvent(receiveCanceled = true)
                public static void missing(RegistryEvent.MissingMappings<Item> event) {
                    for (final RegistryEvent.MissingMappings.Mapping<Item> mapping : event.getAllMappings()) {
                        mapping.warn();
                    }
                }
            }
        """.trimIndent() + "\n"
        Files.createDirectories(root.resolve(subscriber).parent)
        Files.writeString(root.resolve(names), holder)
        Files.writeString(root.resolve(subscriber), source)
        return source
    }

    @Test fun sameTypedKeyOnAStaticFieldDoesNotAuthorizeARewrite(@TempDir root: Path) {
        val source = fixture(root, "ForgeRegistries")
        val rule = NativeMissingMappings()
        val analysis = rule.analyze(root)
        assertEquals(0, analysis.changeCount)
        assertEquals(
            listOf("$subscriber: explicit static import may shadow ForgeRegistries in the generated mapping key"),
            analysis.skipped
        )
        assertEquals(analysis, rule.apply(root))
        assertEquals(source, Files.readString(root.resolve(subscriber)))
        assertEquals(holder, Files.readString(root.resolve(names)))
    }

    @Test fun unrelatedStaticImportStillUsesTheForgeKey(@TempDir root: Path) {
        val source = fixture(root, "OtherRegistries")
        val rule = NativeMissingMappings()
        val analysis = rule.analyze(root)
        assertEquals(1, analysis.changeCount)
        assertEquals(emptyList<String>(), analysis.skipped)
        assertEquals(source, Files.readString(root.resolve(subscriber)))
        assertEquals(analysis, rule.apply(root))
        val result = source.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace("RegistryEvent.MissingMappings<Item>", "net.minecraftforge.registries.MissingMappingsEvent")
            .replace("RegistryEvent.MissingMappings.Mapping<Item>",
                "net.minecraftforge.registries.MissingMappingsEvent.Mapping<Item>")
            .replace("event.getAllMappings()", "event.getAllMappings(ForgeRegistries.Keys.ITEMS)")
        assertEquals(result, Files.readString(root.resolve(subscriber)))
        assertEquals(holder, Files.readString(root.resolve(names)))
    }
}
