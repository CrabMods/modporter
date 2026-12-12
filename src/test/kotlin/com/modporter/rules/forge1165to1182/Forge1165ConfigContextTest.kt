package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ConfigContextTest {
    @TempDir lateinit var root: Path
    private val profile = Forge1165ConfigListenerPass.contextProfile
    private val old = "ModConfig.ModConfigEvent"
    private val target = "net.minecraftforge.fml.event.config.ModConfigEvent"
    private val project get() = root.resolve("project")
    private val folder get() = project.resolve("src/main/java/example")
    private val src get() = folder.resolve("Events.java")
    private val chain = "FMLJavaModLoadingContext.get().getModEventBus()"
    private val text = """
        package example;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
        import net.minecraftforge.fml.config.ModConfig;
        @Mod(Events.ID)
        public class Events {
            public static final String ID = "sample_rules";
            static int callbacks;
            public Events() {
                $chain.addListener(this::setup);
                $chain.addListener(this::reload);
            }
            private void setup(FMLCommonSetupEvent event) {
                callbacks += 2;
            }
            private void reload(ModConfig.ModConfigEvent event) {
                if (event.getConfig().getModId().equals(ID)) {
                    callbacks += 3;
                }
            }
        }
    """.trimIndent()

    private fun inputs(): List<String> {
        val supplied = listOf("old", "target", "oldBus", "targetBus", "targetForge", "targetLanguage")
            .map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(supplied.all { it != null }, "Six original Forge/EventBus and Java language components required")
        return supplied.map { requireNotNull(it) }
    }
    private fun run(preview: Boolean = false, markers: List<String> = inputs(), mode: String = profile) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(
            offline = true, routeRuleInputs = Files.writeString(root.resolve("routes"),
                (listOf(mode) + markers + "").joinToString("\n"))
        ), dryRun = preview)

    private fun install(value: String = text) {
        Files.createDirectories(folder)
        Files.writeString(src, value)
    }

    @Test fun nativeActiveContainerRetainsTheIndependentSetupBindingAndHandlerBody() {
        install()
        val preview = run(true)
        assertEquals(text, Files.readString(src))
        val result = run()
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        assertEquals(1, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(text.replace(old, target), Files.readString(src))
        val again = run()
        assertEquals(0, again.totalErrors + again.totalSkipped + again.totalChanges)
    }

    @Test fun explicitContextTypeAndUnrelatedIdAreNotNameMatched() {
        val alt = text.replace("sample_rules", "variant_2").replace("@Mod(Events.ID)", "@Mod(\"variant_2\")")
            .replace(chain, "net.minecraftforge.fml.javafmlmod.$chain")
            .replace(old, "net.minecraftforge.fml.config.$old")
        install(alt)
        val result = run()
        assertEquals(1, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(alt.replace("net.minecraftforge.fml.config.$old", target), Files.readString(src))
    }

    @Test fun oneBadContextRefusesTheWholeCohortWithoutPublishingResources() {
        install()
        val other = folder.resolve("Second.java")
        val next = text.replace("Events", "Second").replace("sample_rules", "sample_next")
        val pack = project.resolve("src/main/resources/pack.mcmeta")
        Files.createDirectories(pack.parent)
        val header = """{"pack":{"pack_format":6,"description":"reference"}}"""
        Files.writeString(pack, header)
        val variants = listOf(
            next.replace("@Mod(Second.ID)", ""),
            next.replace("@Mod(Second.ID)", "@Mod(\"other_owner\")"),
            next.replace("@Mod(Second.ID)", "@Mod(\"sample_next\")").replace("\"sample_next\";", "new String(\"sample_next\");"),
            next.replace("public Second()", "private Second()"),
            next.replace("public Second()", "public Second(int value)"),
            next.replace("public Second()", "private Second(int unused) {} public Second()"),
            next.replace("public class Second", "public abstract class Second"),
            next.replace("$chain.addListener(this::reload);",
                "net.minecraftforge.eventbus.api.IEventBus local = $chain; local.addListener(this::reload);"),
            next.replace("$chain.addListener(this::reload);",
                "((FMLJavaModLoadingContext) null).get().getModEventBus().addListener(this::reload);"),
            next.replace("$chain.addListener(this::reload);",
                "FMLJavaModLoadingContext c = null; c.get().getModEventBus().addListener(this::reload);"),
            next.replace("$chain.addListener(this::reload);",
                "$chain.addListener(this::reload); $chain.addListener(this::reload);"),
            next.replace("callbacks += 3;", "callbacks += Second.class.getDeclaredMethods().length;"),
            next.replace("callbacks += 3;", "callbacks += event.hashCode();")
        )
        for (variant in variants) {
            Files.writeString(other, variant)
            val result = run()
            assertEquals(0, result.totalChanges, variant)
            assertTrue(result.totalErrors + result.totalSkipped > 0, variant)
            assertEquals(text, Files.readString(src))
            assertEquals(variant, Files.readString(other))
            assertEquals(header, Files.readString(pack))
        }
    }

    @Test fun contextIdentityDoesNotFallBackToBusOnlyOrReorderedProducers() {
        install()
        val roles = inputs()
        for (invalid in listOf(roles.dropLast(1), roles + roles.last(), roles.take(5) + roles.first(),
            roles.take(4) + roles.takeLast(2).reversed())) {
            val result = run(markers = invalid)
            assertEquals(0, result.totalChanges)
            assertTrue(result.totalErrors > 0)
            assertEquals(text, Files.readString(src))
        }
        val narrower = run(markers = roles.dropLast(1), mode = Forge1165ConfigListenerPass.profile)
        assertEquals(0, narrower.totalChanges)
        assertTrue(narrower.totalErrors + narrower.totalSkipped > 0)
        assertEquals(text, Files.readString(src))
    }

    private fun specPairs(): List<String> {
        val pairs = listOf("oldCore", "newCore", "oldLang", "newLang", "oldGuava", "newGuava")
            .map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(pairs.all { it != null }, "Original, ordered config declaration libraries required")
        return pairs.map { requireNotNull(it) }
    }

    @Test fun companionDeclarationsAreVerifiedButNotRewritten() {
        install(text.replace("callbacks += 3;", "callbacks += Values.flag() ? 3 : 5;"))
        val definitions = """
            package example;
            import com.electronwill.nightconfig.core.CommentedConfig;
            import com.google.common.collect.Lists;
            import org.apache.commons.lang3.tuple.Pair;
            import net.minecraftforge.common.ForgeConfigSpec;
            final class Values {
                static final Pair<Values, ForgeConfigSpec> links = new ForgeConfigSpec.Builder().configure(Values::new);
                final ForgeConfigSpec.BooleanValue enabled;
                Values(ForgeConfigSpec.Builder builder) {
                    enabled = builder.define("enabled", true);
                }
                static boolean flag() {
                    CommentedConfig snapshot = CommentedConfig.inMemory();
                    snapshot.set(Lists.newArrayList("enabled"), links.getLeft().enabled.get());
                    return snapshot.get("enabled");
                }
            }
        """.trimIndent()
        val companion = Files.writeString(folder.resolve("Values.java"), definitions)
        val original = Files.readString(src)
        val reduced = run()
        assertEquals(0, reduced.totalChanges)
        assertTrue(reduced.totalErrors + reduced.totalSkipped > 0)
        assertEquals(original, Files.readString(src))
        val roles = inputs() + specPairs()
        val result = run(markers = roles)
        assertEquals(1, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(original.replace(old, target), Files.readString(src))
        assertEquals(definitions, Files.readString(companion))
        val again = run(markers = roles)
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
    }

    @Test fun optionalSpecClasspathIsNeverOpenEnded() {
        install()
        val extra = specPairs()
        val roles = inputs()
        for (bad in listOf(extra.dropLast(1), extra.take(2), extra + extra.first(), extra.reversed(),
            extra.drop(2) + extra.take(2), extra.dropLast(1) + extra.first())) {
            val result = run(markers = roles + bad)
            assertEquals(0, result.totalChanges)
            assertTrue(result.totalErrors > 0)
            assertEquals(text, Files.readString(src))
        }
        val source = "package com.google.common.collect; public class Lists {}"
        val foreign = Files.writeString(folder.resolve("Lists.java"), source)
        val result = run(markers = roles + extra)
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertEquals(text, Files.readString(src))
        assertEquals(source, Files.readString(foreign))
    }
}
