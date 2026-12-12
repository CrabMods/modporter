package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeNativeDataLifecycleTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java/test")
    private val entry = """
        package test;
        import net.minecraftforge.data.loading.DatagenModLoader;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
        @Mod(Setup.ID)
        @Mod.EventBusSubscriber(modid=Setup.ID, bus=Mod.EventBusSubscriber.Bus.MOD)
        public class Setup {
            static final String ID = "example";
            @SubscribeEvent public static void onData(GatherDataEvent event) {
                if (!DatagenModLoader.isRunningDataGen()) return;
                final var gen=event.getGenerator();
                if (event.includeClient()) {
                    gen.addProvider(/* here */ new Models(gen, event.getExistingFileHelper()));
                }
                if (event.includeServer()) {
                    gen.addProvider(new Tables(gen));
                }
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val model = """
        package test;
        import net.minecraft.data.DataGenerator;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.client.model.generators.ItemModelProvider;
        class Models extends ItemModelProvider {
            Models(DataGenerator g, ExistingFileHelper f) {super(g,Setup.ID,f);}
            @Override protected void registerModels() {}
        }
        class Tables extends net.minecraft.data.loot.LootTableProvider {
            Tables(DataGenerator g) {super(g);}
        }
    """.trimIndent()
    private fun proof(): ForgeNativeDataLifecycle {
        val manifest = listOf("Old", "Target").flatMap {
            val path = System.getProperty("modporter.test.namedResource" + it + "Manifest")
            assumeTrue(path != null, "Both pinned named SDK manifests are required")
            val hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(requireNotNull(path))))
            listOf(HexFormat.of().formatHex(hash), path)
        }.joinToString("\t")
        return ForgeNativeDataLifecycle(manifest)
    }
    private fun put(source: String, provider: String) {
        Files.createDirectories(root)
        Files.writeString(root.resolve("Setup.java"), source)
        Files.writeString(root.resolve("Models.java"), provider)
    }
    private fun hold(source: String = entry, provider: String = model) {
        put(source, provider)
        val result = proof().apply(project)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(source, Files.readString(root.resolve("Setup.java")))
        assertEquals(provider, Files.readString(root.resolve("Models.java")))
    }
    @Test fun retainSideArmsAndFreshConstruction() {
        put(entry, model)
        val pass = proof()
        val preview = pass.analyze(project)
        assertTrue(preview.refusals.isEmpty(), preview.toString())
        assertEquals(entry, Files.readString(root.resolve("Setup.java")))
        val result = pass.apply(project)
        assertEquals(preview.changes, result.changes)
        assertEquals(3, result.changes.size)
        assertEquals(entry.replace("net.minecraftforge.forge.event.lifecycle", "net.minecraftforge.data.event")
            .replace("new Models(", "true, new Models(").replace("new Tables(", "true, new Tables("),
            Files.readString(root.resolve("Setup.java")))
        assertEquals(model, Files.readString(root.resolve("Models.java")))
    }
    @Test fun wrongEventBus() = hold(entry.replace("Bus.MOD", "Bus.FORGE"))
    @Test fun noInventedLoaderGuard() = hold(entry.replace("if (!DatagenModLoader.isRunningDataGen()) return;", ""))
    @Test fun noUnknownCaller() = hold(entry + "\r\nclass Other { void run(){ Setup.onData(null); } }")
    @Test fun noOtherClassLiteral() = hold(entry + "\r\nclass Other { Class<?> t=GatherDataEvent.class; }")
    @Test fun noRepeatedProviderIdentity() = hold(entry.replace("new Tables(gen)", "new Models(gen, event.getExistingFileHelper())"))
    @Test fun noProviderNameEffects() = hold(provider = model.replace("Tables(DataGenerator",
        "public String getName(){System.out.println(1);return \"x\";} Tables(DataGenerator"))
    @Test fun noProviderInitializer() = hold(provider = model.replace("Tables(DataGenerator",
        "{System.out.println(1);} Tables(DataGenerator"))
    @Test fun noUnknownNamespace() = hold(provider = model.replace("super(g,Setup.ID", "super(g,\"another\""))
    @Test fun targetProviderMustBind() = hold(provider = model.replace("void registerModels() {}",
        "void registerModels() { net.minecraft.network.chat.TextComponent x = null; }"))
    @Test fun userGeneratorEscape() = hold(entry.replace("if (event.includeClient())", "gen.getClass(); if (event.includeClient())"))
}

