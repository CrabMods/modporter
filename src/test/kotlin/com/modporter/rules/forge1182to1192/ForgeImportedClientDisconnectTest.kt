package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeImportedClientDisconnectTest {
    @TempDir lateinit var project: Path

    private val source = """
        package demo.client;
        import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
        import static demo.Values.NAMESPACE;
        import static net.minecraftforge.api.distmarker.Dist.CLIENT;
        @EventBusSubscriber(modid=NAMESPACE, value=CLIENT)
        public class ClientEvents {
            private static final java.util.Map<String,String> CACHE = new java.util.HashMap<>();
            @SubscribeEvent
            public static void disconnect(LoggedOutEvent event) {
                CACHE.clear();
            }
        }
    """.trimIndent() + "\n"

    private fun put(rel: String, body: String): Path = project.resolve(rel).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, body)
    }

    private fun prepare(body: String, id: String, mutable: Boolean, ownField: Boolean = false): Path {
        put("src/main/resources/META-INF/mods.toml", "[[mods]]\nmodId=\"$id\"\n")
        put("src/main/java/demo/Values.java",
            "package demo; public class Values { public static " + (if (mutable) "" else "final ") +
                "String NAMESPACE = \"orchard\"; }\n")
        val root = if (ownField) """
            package demo;
            import net.minecraftforge.fml.common.Mod;
            @Mod(Root.NAMESPACE)
            public class Root { public static final String NAMESPACE = "orchard"; }
        """ else """
            package demo;
            import net.minecraftforge.fml.common.Mod;
            import static demo.Values.NAMESPACE;
            @Mod(value=NAMESPACE)
            public class Root {}
        """
        put("src/main/java/demo/Root.java", root.trimIndent() + "\n")
        return put("src/main/java/demo/client/ClientEvents.java", body)
    }

    private fun pass(): ForgeClientDisconnectObserver =
        ForgeClientDisconnectObserver.select(MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")),
            allowExperimental = true,
        ), ForwardOutput(), claimed = false)!!

    @Test fun symbolicStockMarkerOnlyRenamesUnusedEvent() {
        val f = prepare(source, "orchard", false)
        val pass = pass()
        val a = pass.analyze(project)
        assertEquals(2, a.changes.size)
        assertTrue(a.skipped.isEmpty())
        assertEquals(source, Files.readString(f))
        assertEquals(a.changes, pass.apply(project).changes)
        assertEquals(source.replace("LoggedOutEvent", "LoggingOut"), Files.readString(f))
    }

    @Test fun explicitClientMarkerStillWorksWithAProvenOwnClassSymbolicEntry() {
        val explicit = source.replace("import net.minecraftforge.fml.common.Mod.EventBusSubscriber;",
            "import net.minecraftforge.fml.common.Mod;\nimport net.minecraftforge.api.distmarker.Dist;")
            .replace("import static demo.Values.NAMESPACE;\n", "")
            .replace("import static net.minecraftforge.api.distmarker.Dist.CLIENT;\n", "")
            .replace("@EventBusSubscriber(modid=NAMESPACE, value=CLIENT)",
                "@Mod.EventBusSubscriber(modid=\"orchard\", value=Dist.CLIENT, bus=Mod.EventBusSubscriber.Bus.FORGE)")
        val f = prepare(explicit, "orchard", false, ownField = true)
        val pass = pass()
        val a = pass.analyze(project)
        assertTrue(a.skipped.isEmpty())
        assertEquals(2, a.changes.size)
        assertEquals(a.changes, pass.apply(project).changes)
        assertEquals(explicit.replace("LoggedOutEvent", "LoggingOut"), Files.readString(f))
    }

    @Test fun multilineTomlCannotImpersonateModsHeader() {
        val f = prepare(source, "orchard", false)
        put("src/main/resources/META-INF/mods.toml",
            "description=\"\"\"\n[[mods]]\nmodId=\"orchard\"\n\"\"\"\n")
        val pass = pass()
        val a = pass.analyze(project)
        assertTrue(a.changes.isEmpty())
        assertEquals(1, a.skipped.size)
        assertEquals(a, pass.apply(project))
        assertEquals(source, Files.readString(f))
    }

    @Test fun quotedDuplicateModIdCannotBeIgnored() {
        val f = prepare(source, "orchard", false)
        put("src/main/resources/META-INF/mods.toml",
            "[[mods]]\nmodId=\"orchard\"\n\"modId\"=\"another\"\n")
        val pass = pass()
        val a = pass.analyze(project)
        assertTrue(a.changes.isEmpty())
        assertEquals(1, a.skipped.size)
        assertEquals(a, pass.apply(project))
        assertEquals(source, Files.readString(f))
    }

    private fun hold(body: String = source, id: String = "orchard", mutable: Boolean = false,
        extra: Pair<String, String>? = null) {
        val f = prepare(body, id, mutable)
        extra?.let { put(it.first, it.second) }
        val pass = pass()
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertTrue(result.changes.isEmpty())
            assertEquals(listOf("src/main/java/demo/client/ClientEvents.java: unproved stock client disconnect subscriber; source retained"),
                result.skipped)
        }
        assertEquals(body, Files.readString(f))
    }

    @Test fun disagreementInManifestStaysOld() = hold(id = "another")
    @Test fun mutableNamespaceStaysOld() = hold(mutable = true)
    @Test fun foreignClientMarkerStaysOld() = hold(source.replace("net.minecraftforge.api.distmarker.Dist.CLIENT", "demo.Other.CLIENT"))
    @Test fun unrelatedMixinIsNotExcused() = hold(extra =
        "src/main/java/demo/Injecting.java" to "package demo; @org.spongepowered.asm.mixin.Mixin(String.class) class Injecting {}")
    @Test fun customBuildIsNotExcused() = hold(extra =
        "build.gradle" to "tasks.named('compileJava') { source(fileTree('extensions')) }\n")
    @Test fun actualEventReadsNotAdmitted() = hold(source.replace("CACHE.clear();", "event.getConnection(); CACHE.clear();"))
    @Test fun handWiredReferenceStaysOld() = hold(extra = "src/main/java/demo/client/Manual.java" to
        "package demo.client; class Manual { Object f = (java.util.function.Consumer<net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent>) ClientEvents::disconnect; }")
    @Test fun explicitBusIsNotInTheImportedMarkerSlice() = hold(source.replace("value=CLIENT)", "value=CLIENT, bus=EventBusSubscriber.Bus.MOD)"))
}
