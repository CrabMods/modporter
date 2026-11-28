package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612IntegratedServerStartTick
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/**
 * 1.21.1 ran the integrated server's first loop iteration as a full tick before any login; 26.1.2 pauses it while no player
 * is online. Projects registering server or level tick listeners get one generated client mixin restoring that tick.
 */
class Neo2612IntegratedServerStartTickTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    private fun api(): Path {
        val api = temp.resolve("api")
        mapOf(
            "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
            "net/neoforged/bus/api/Event.java" to "package net.neoforged.bus.api; public abstract class Event {}",
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/bus/api/EventPriority.java" to "package net.neoforged.bus.api; public enum EventPriority { HIGH, NORMAL, LOW }",
            "net/neoforged/bus/api/IEventBus.java" to """
                package net.neoforged.bus.api;
                public interface IEventBus {
                    void register(Object target);
                    <T extends Event> void addListener(java.util.function.Consumer<T> listener);
                    <T extends Event> void addListener(EventPriority priority, boolean cancelled, Class<T> type, java.util.function.Consumer<T> listener);
                }
            """.trimIndent(),
            "net/neoforged/fml/common/EventBusSubscriber.java" to """
                package net.neoforged.fml.common;
                public @interface EventBusSubscriber { String modid() default ""; net.neoforged.api.distmarker.Dist[] value() default {}; }
            """.trimIndent(),
            "net/neoforged/neoforge/common/NeoForge.java" to
                "package net.neoforged.neoforge.common; public class NeoForge { public static final net.neoforged.bus.api.IEventBus EVENT_BUS = null; }",
            "net/neoforged/neoforge/registries/DeferredRegister.java" to
                "package net.neoforged.neoforge.registries; public class DeferredRegister { public void register(net.neoforged.bus.api.IEventBus bus) {} }",
        ).forEach { (name, value) -> put(api, name, value) }
        for (event in listOf("ServerTickEvent", "LevelTickEvent", "PlayerTickEvent")) put(api, "net/neoforged/neoforge/event/tick/$event.java", """
            package net.neoforged.neoforge.event.tick;
            public abstract class $event extends net.neoforged.bus.api.Event {
                public static class Pre extends $event {}
                public static class Post extends $event {}
            }
        """.trimIndent())
        return api
    }

    private var projects = 0

    /** The family over [sources] as one project, with the generated mixins it registered for that project. */
    private fun detect(vararg sources: Pair<String, String>): Pair<Neo2612IntegratedServerStartTick, List<Neo2612GeneratedMixins.Mixin>> {
        val project = temp.resolve("mod-" + projects++)
        val java = project.resolve("src/main/java")
        sources.forEach { (name, value) -> put(java, name, value.trimIndent()) }
        // The generated mixin package names the mod.
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\nversion=\"1.0\"\n")
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(java, config))
        val units = sources.map { (name, _) -> JavaParser(config).parse(java.resolve(name)).result.orElseThrow() }
        val mixins = Neo2612GeneratedMixins()
        return Neo2612IntegratedServerStartTick(project, units, mixins) to mixins.registered(project)
    }

    private val cache = "com/example/Cache.java" to """
        package com.example;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.neoforge.event.tick.ServerTickEvent;
        public class Cache {
            private static final Cache INSTANCE = new Cache();
            public static Cache getInstance() { return INSTANCE; }
            @SubscribeEvent public void tickStart(ServerTickEvent.Post event) {}
        }
    """

    @Test fun `an instance tick subscriber registered on an event bus gets the client start-tick mixin`() {
        val (startTick, mixins) = detect(cache, "com/example/ExampleMod.java" to """
            package com.example;
            import net.neoforged.neoforge.common.NeoForge;
            public class ExampleMod { public ExampleMod() { NeoForge.EVENT_BUS.register(Cache.getInstance()); } }
        """)
        assertTrue(startTick.used)
        val mixin = mixins.single()
        assertEquals(Neo2612IntegratedServerStartTick.MIXIN, mixin.name)
        assertEquals("net.minecraft.client.server.IntegratedServer", mixin.target)
        assertEquals(Neo2612GeneratedMixins.Side.CLIENT, mixin.side)
        // minecraft-patched-26.1.2.126-sources.jar net/minecraft/client/server/IntegratedServer.java
        assertEquals("4bbcaadfa732635dd090894884900bb07c3beac82d6c493d5db5eddaf9015887", mixin.targetSourceSha256)
        // The branch test (third read of `paused`, bytecode offset 86) only; `paused` is never written.
        assertTrue(mixin.source.contains("value = \"FIELD\", target = \"Lnet/minecraft/client/server/IntegratedServer;paused:Z\"") &&
            mixin.source.contains("opcode = Opcodes.GETFIELD, ordinal = 2") && mixin.source.contains(GUARD), mixin.source)
        assertFalse(Regex("""paused\s*=[^=]""").containsMatchIn(mixin.source.substringAfter("class ")), mixin.source)
        val note = startTick.notes().single()
        assertEquals(Neo2612IntegratedServerStartTick.SECTION, note.section)
        assertTrue(note.text.contains("com.example.Cache#tickStart(ServerTickEvent.Post) via IEventBus#register") &&
            note.text.contains("game time +1") && note.text.contains("IntegratedServer.java:130"), note.text)
    }

    @Test fun `subscriber classes, addListener arguments and level ticks trigger whatever their Dist`() {
        val (clientSubscriber, clientMixins) = detect("com/example/ClientTicks.java" to """
            package com.example;
            import net.neoforged.api.distmarker.Dist;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.event.tick.LevelTickEvent;
            @EventBusSubscriber(modid = "example", value = Dist.CLIENT)
            public class ClientTicks { @SubscribeEvent public static void onLevelTick(LevelTickEvent.Post event) {} }
        """)
        // The integrated server posts its level ticks on the same bus in the client process.
        assertTrue(clientSubscriber.used && clientMixins.size == 1, clientSubscriber.notes().joinToString())
        val (lambda, _) = detect("com/example/Listeners.java" to """
            package com.example;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.tick.LevelTickEvent;
            public class Listeners { public static void init() { NeoForge.EVENT_BUS.addListener((LevelTickEvent.Pre event) -> {}); } }
        """)
        assertTrue(lambda.used && lambda.notes().single().text.contains("LevelTickEvent.Pre"), lambda.notes().joinToString())
        val (typed, _) = detect("com/example/Typed.java" to """
            package com.example;
            import net.neoforged.bus.api.EventPriority;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.tick.ServerTickEvent;
            public class Typed {
                static void onTick(ServerTickEvent.Pre event) {}
                public static void init() { NeoForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerTickEvent.Pre.class, Typed::onTick); }
            }
        """)
        assertTrue(typed.used, typed.notes().joinToString())
    }

    @Test fun `unregistered tick subscribers, other registries and other events do not trigger`() {
        val (unregistered, mixins) = detect(cache, "com/example/ExampleMod.java" to """
            package com.example;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ExampleMod { public ExampleMod(DeferredRegister items) { items.register(NeoForge.EVENT_BUS); } }
        """)
        assertFalse(unregistered.used)
        assertTrue(mixins.isEmpty() && unregistered.notes().isEmpty())
        val (players, _) = detect("com/example/PlayerTicks.java" to """
            package com.example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.tick.PlayerTickEvent;
            @EventBusSubscriber(modid = "example")
            public class PlayerTicks {
                @SubscribeEvent public static void onPlayerTick(PlayerTickEvent.Post event) {}
                public static void init() { NeoForge.EVENT_BUS.addListener(PlayerTicks::onPlayerTick); NeoForge.EVENT_BUS.register(new PlayerTicks()); }
            }
        """)
        assertFalse(players.used)
    }

    /**
     * The guard against 26.1.2 IntegratedServer#tickServer (IntegratedServer.java:128-160) and MinecraftServer#runServer
     * (isReady after each iteration, MinecraftServer.java:794; tickCount++ in tickServer, :1000): with any number of chained
     * copies of the modifier, the first iteration of an empty integrated server ticks once, later ones stay paused, and no
     * running-to-paused autosave happens.
     */
    @Test fun `chained copies from several ported mods still add exactly one tick and no autosave`() {
        val source = detect(cache, "com/example/ExampleMod.java" to """
            package com.example;
            import net.neoforged.neoforge.common.NeoForge;
            public class ExampleMod { public ExampleMod() { NeoForge.EVENT_BUS.register(new Cache()); } }
        """).second.single().source
        assertTrue(source.contains(GUARD), source)
        for (copies in 0..3) {
            var paused = true; var tickCount = 0; var ready = false; var autosaves = 0
            fun iteration(clientPaused: Boolean, players: Int) {
                val wasPaused = paused
                paused = clientPaused || players == 0
                if (!wasPaused && paused) autosaves++
                var branch = paused
                // `return paused && (server.isReady() || server.getTickCount() != 0);` chained `copies` times.
                repeat(copies) { branch = branch && (ready || tickCount != 0) }
                if (!branch) tickCount++
                ready = true
            }
            repeat(5) { iteration(clientPaused = false, players = 0) }
            assertEquals(if (copies == 0) 0 else 1, tickCount, "copies=$copies")
            assertEquals(0, autosaves, "copies=$copies")
            iteration(clientPaused = false, players = 1)
            assertEquals(if (copies == 0) 1 else 2, tickCount, "copies=$copies")
        }
    }

    private companion object {
        const val GUARD = "return paused && (server.isReady() || server.getTickCount() != 0);"
    }
}
