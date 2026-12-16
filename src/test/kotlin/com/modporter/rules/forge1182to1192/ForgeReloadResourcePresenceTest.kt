package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeReloadResourcePresenceTest {
    @TempDir lateinit var project: Path

    private val source = """
        package orchard;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.server.packs.resources.ResourceManager;
        import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
        import net.minecraft.util.profiling.ProfilerFiller;
        public class OrchardReload extends SimplePreparableReloadListener<Void> {
            @Override protected Void prepare(ResourceManager manager, ProfilerFiller profiler) { return null; }
            @Override protected void apply(Void value, ResourceManager manager, ProfilerFiller profiler) {
                ResourceLocation key = new ResourceLocation("orchard", "catalog.json");
                if (manager.hasResource(key)) found();
            }
            private void found() {}
        }
    """.trimIndent() + "\n"
    private val local = "src/main/java/orchard/OrchardReload.java"
    private val registry = "src/main/java/orchard/Listeners.java"
    private val stock = """
        package orchard;
        import net.minecraftforge.event.AddReloadListenerEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        public class Listeners {
            @SubscribeEvent
            public static void register(AddReloadListenerEvent event) {
                event.addListener(new OrchardReload());
            }
        }
    """.trimIndent() + "\n"

    private fun put(key: String, body: String) = project.resolve(key).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, body)
    }

    private fun check(body: String = source, yes: Boolean = false, extra: Pair<String, String>? = null,
        registration: String = stock) {
        val file = put(local, body)
        put(registry, registration)
        extra?.let { put(it.first, it.second) }
        val pass = ForgeReloadResourcePresence()
        val a = pass.analyze(project)
        assertEquals(body, Files.readString(file))
        assertEquals(a, pass.apply(project))
        if (yes) {
            assertTrue(a.skipped.isEmpty())
            assertEquals(listOf("manager.hasResource(key)"), a.changes.map { it.before })
            assertEquals(listOf("manager.getResource(key).isPresent()"), a.changes.map { it.after })
            assertEquals(body.replace("manager.hasResource(key)", "manager.getResource(key).isPresent()"), Files.readString(file))
        } else {
            assertTrue(a.changes.isEmpty())
            assertEquals(listOf("$local: unproved native reload resource presence; source retained"), a.skipped)
            assertEquals(body, Files.readString(file))
        }
        assertEquals(registration, Files.readString(project.resolve(registry)))
        extra?.let { assertEquals(it.second, Files.readString(project.resolve(it.first))) }
    }

    @Test fun stockApplyPreservesBranchAndOnlyQueriesPresence() = check(yes = true)
    @Test fun oldOpenAndListSiblingsStayUnchanged() = check(source.replace("    private void found() {}",
        "    private void found() {}\n" +
            "    java.io.InputStream read(ResourceManager m, ResourceLocation key) throws java.io.IOException {\n" +
            "        return m.getResource(key).getInputStream();\n    }\n" +
            "    Object list(ResourceManager m) { return m.listResources(\"orchard\", path -> path.endsWith(\"json\")); }"), yes = true)
    @Test fun reassignedManagerStaysWhole() = check(source.replace("if (manager.hasResource(key))", "manager = null;\n        if (manager.hasResource(key))"))
    @Test fun nonBranchCallStaysWhole() = check(source.replace("if (manager.hasResource(key)) found();", "boolean exists = manager.hasResource(key);"))
    @Test fun helperReceiverStaysWhole() = check(source.replace("if (manager.hasResource(key)) found();", "check(manager, key);\n    }\n" +
        "    void check(ResourceManager manager, ResourceLocation key) { if (manager.hasResource(key)) found();"))
    @Test fun bypassingStockApplyDispatchStaysWhole() = check(extra = "src/main/java/orchard/Manual.java" to
        "package orchard; class Manual { void direct(OrchardReload reload) { reload.apply(null,null,null); } }")
    @Test fun alternateManagerPassedToInheritedSixArgumentReloadStaysWhole() = check(
        extra = "src/main/java/orchard/ManualReload.java" to """
            package orchard;
            import java.util.concurrent.Executor;
            import net.minecraft.server.packs.resources.PreparableReloadListener.PreparationBarrier;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.util.profiling.ProfilerFiller;
            class ManualReload {
                void run(OrchardReload listener, PreparationBarrier barrier, ResourceManager alternate,
                    ProfilerFiller prep, ProfilerFiller apply, Executor bg, Executor game) {
                    listener.reload(barrier, alternate, prep, apply, bg, game);
                }
            }
        """.trimIndent())
    @Test fun boundReloadReferenceCanSupplyAnAlternateManagerAndStaysWhole() = check(
        extra = "src/main/java/orchard/References.java" to """
            package orchard;
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.Executor;
            import net.minecraft.server.packs.resources.PreparableReloadListener.PreparationBarrier;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.util.profiling.ProfilerFiller;
            class References {
                interface Invoke {
                    CompletableFuture<Void> run(PreparationBarrier barrier, ResourceManager alternate,
                        ProfilerFiller prep, ProfilerFiller apply, Executor bg, Executor game);
                }
                Invoke bind(OrchardReload listener) { return listener::reload; }
            }
        """.trimIndent())
    @Test fun resourceListenerAllocationOutsideStockEventStaysWhole() = check(
        extra = "src/main/java/orchard/OtherStartup.java" to
            "package orchard; class OtherStartup { final OrchardReload listener = new OrchardReload(); }")
    @Test fun genericCollectionWiringIsNotAStockEventProof() = check(registration =
        stock.replace("event.addListener(new OrchardReload());", "java.util.List.of(new OrchardReload());"))
    @Test fun generatedRoleOwnerStaysWhole() = check(extra = "src/generated/java/net/minecraft/server/packs/resources/ResourceManager.java" to
        "package net.minecraft.server.packs.resources; public interface ResourceManager {}")
    @Test fun ambiguousForeignBaseStaysWhole() = check(source.replace(
        "import net.minecraft.server.packs.resources.SimplePreparableReloadListener;", "import custom.SimplePreparableReloadListener;"))
    @Test fun conditionUsingCallbackFromLambdaStaysWhole() = check(source.replace(
        "if (manager.hasResource(key)) found();", "Runnable pending = () -> { ResourceLocation key2 = key; if (manager.hasResource(key2)) found(); };"))

    private fun orderInput(predicate: String, keyType: String = "ResourceLocation"): String =
        source.replace("if (manager.hasResource(key)) found();",
            "for ($keyType item : manager.listResources(\"factions\", $predicate)) found();")

    private fun orderCase(body: String, expected: String?, extra: Pair<String, String>? = null) {
        val f = put(local, body)
        put(registry, stock)
        extra?.let { put(it.first, it.second) }
        val pass = ForgeReloadResourcePresence()
        val first = pass.analyze(project)
        assertEquals(body, Files.readString(f))
        assertEquals(first, pass.apply(project))
        if (expected == null) {
            assertTrue(first.changes.isEmpty())
            assertEquals(listOf("$local: unproved ordered native reload resource keys; source retained"), first.skipped)
        } else {
            assertTrue(first.skipped.isEmpty())
            assertTrue(first.changes.isNotEmpty())
            assertEquals(List(first.changes.size) { "forge-reload-ordered-resource-keys" }, first.acceptedMatches)
        }
        assertEquals(expected ?: body, Files.readString(f))
        assertEquals(stock, Files.readString(project.resolve(registry)))
        extra?.let { assertEquals(it.second, Files.readString(project.resolve(it.first))) }
    }

    @Test fun stockOrderedKeysUsePureSuffixAndNeverOpenTheResource() {
        val old = orderInput("path -> path.endsWith(\"json\")")
        orderCase(old, old.replace("path -> path.endsWith(\"json\"))", "path -> path.getPath().endsWith(\"json\")).keySet()"))
    }
    @Test fun stockBothOrderedPrefixesKeepTheirOwnLoops() {
        val old = orderInput("path -> path.endsWith(\".json\")").replace(
            "for (ResourceLocation item : manager.listResources(\"factions\", path -> path.endsWith(\".json\"))) found();",
            "for (ResourceLocation a : manager.listResources(\"factions\", p -> p.endsWith(\".json\"))) found();\n" +
                "        for (ResourceLocation b : manager.listResources(\"chat\", p -> p.endsWith(\"json\"))) found();")
        orderCase(old, old.replace("p -> p.endsWith(\".json\"))", "p -> p.getPath().endsWith(\".json\")).keySet()")
            .replace("p -> p.endsWith(\"json\"))", "p -> p.getPath().endsWith(\"json\")).keySet()"))
    }
    @Test fun pathSeparatorCouldDistinguishTheOldCallbackSubject() =
        orderCase(orderInput("path -> path.endsWith(\"sub/file.json\")"), null)
    @Test fun sourcePredicateMayBeEffectful() =
        orderCase(orderInput("path -> use(path)").replace("private void found() {}", "private void found() {} private boolean use(String p) { return true; }"), null)
    @Test fun literalSuffixMustNotBeComputed() =
        orderCase(orderInput("path -> path.endsWith(key.toString())"), null)
    @Test fun typedDifferentElementAndCustomPrefixStayWhole() =
        orderCase(orderInput("path -> path.endsWith(\"json\")", "Object").replace("\"factions\"", "\"factions/sub\""), null)
    @Test fun orderedListingDoesNotBorrowAnAlternateReloadManager() =
        orderCase(orderInput("path -> path.endsWith(\"json\")"), null,
            "src/main/java/orchard/Outside.java" to """
                package orchard;
                import java.util.concurrent.Executor;
                import net.minecraft.server.packs.resources.PreparableReloadListener.PreparationBarrier;
                import net.minecraft.server.packs.resources.ResourceManager;
                import net.minecraft.util.profiling.ProfilerFiller;
                class Outside {
                    void run(OrchardReload listener, PreparationBarrier barrier, ResourceManager other,
                        ProfilerFiller a, ProfilerFiller b, Executor bg, Executor game) {
                        listener.reload(barrier, other, a, b, bg, game);
                    }
                }
            """.trimIndent())
    @Test fun incomparableListDoesNotUndoPreviouslySupportedPresence() {
        val body = source.replace("if (manager.hasResource(key)) found();",
            "if (manager.hasResource(key)) found();\n        " +
                "for (ResourceLocation item : manager.listResources(\"factions\", p -> p.endsWith(\"sub/file.json\"))) found();")
        val file = put(local, body)
        put(registry, stock)
        val pass = ForgeReloadResourcePresence()
        val result = pass.analyze(project)
        assertEquals(result, pass.apply(project))
        assertEquals(listOf("forge-reload-resource-presence"), result.acceptedMatches)
        assertEquals(listOf("$local: unproved ordered native reload resource keys; source retained"), result.skipped)
        assertEquals(body.replace("manager.hasResource(key)", "manager.getResource(key).isPresent()"), Files.readString(file))
    }

}
