package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ItemModelNamesTest {
    @TempDir lateinit var root: Path
    private val owner = Forge1192ModelProvidersDatagen
    private val launcher = """
        package test;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.data.event.GatherDataEvent;
        public class Collect {
            public static void gather(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput out = gen.getPackOutput();
                ExistingFileHelper files = event.getExistingFileHelper();
                if (event.includeClient()) {
                    gen.addProvider(true, new Icons(out, files));
                }
            }
        }
    """.trimIndent()
    private val descriptor = """
        package meta;
        public final class Labels {
            public static final String DOMAIN = "lab";
            public static final String NAME = "Laboratory";
        }
    """.trimIndent()
    private val model = """
        package test;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.client.model.generators.ItemModelProvider;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import meta.Labels;
        public class Icons extends ItemModelProvider {
            public Icons(PackOutput root, ExistingFileHelper f) { super(root, Labels.DOMAIN, f); }
            @Override protected void registerModels() { withExistingParent("chip", "item/generated"); }
            @Override public String getName() { return Labels.NAME + " equipment"; }
        }
    """.trimIndent()
    private fun java(rel: String, text: String) = root.resolve("src/main/java/$rel.java").also {
        it.parent.createDirectories()
        it.writeText(text)
    }
    private fun write(view: String = model, collect: String = launcher, labels: String = descriptor) {
        java("meta/Labels", labels)
        java("test/Icons", view)
        java("test/Collect", collect)
    }
    private fun held() {
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = owner.analyze(root)
        assertTrue(dry.errorCount > 0 && dry.changes.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(dry, owner.apply(root))
        assertTrue(Forge1192DataProviders.apply(root).changes.isEmpty())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun constantNameAndNativeBodyRemainVerbatim() {
        write()
        val dry = owner.analyze(root)
        assertEquals(2, dry.changes.size)
        assertEquals(1, dry.acceptedMatches.count { it == Forge1192ItemModelNames.ID })
        assertEquals(0, Forge1192DataProviders.analyze(root, listOf(dry)).errorCount)
        assertEquals(dry, owner.apply(root))
        val file = root.resolve("src/main/java/test/Icons.java")
        assertEquals(model.replace("PackOutput", "DataGenerator"), file.readText())
        val entry = file.resolveSibling("Collect.java").readText()
        assertTrue("new Icons(gen, files)" in entry && "includeClient()" in entry && "PackOutput" !in entry)
        assertTrue(owner.apply(root).changes.isEmpty())
    }

    @Test fun repeatedReadsMustNotChangeTheValueOrRunAUserCallback() {
        for (text in listOf(
            descriptor.replace("final String NAME", "String NAME"),
            descriptor.replace("\"Laboratory\"", "String.valueOf(3)"),
            descriptor.replace("package meta", "package legacy"),
            descriptor.replace("public static final String DOMAIN", "public static String DOMAIN"),
        )) { write(labels = text); held() }
        for (view in listOf(
            model.replace("Labels.NAME", "Labels.NAME.toUpperCase()"),
            model.replace("Labels.DOMAIN", "\"lab\""),
            model.replace("String getName", "synchronized String getName"),
            model.replace("@Override protected", "static Labels Labels; @Override protected"),
            model.replace("@Override protected", "public void generateAll(net.minecraft.data.CachedOutput cache) {} @Override protected"),
        )) { write(view); held() }
    }

    @Test fun checkUnwrittenPeersAndSubclassesToo() {
        write()
        for (peer in listOf(
            "package test; class Child extends Icons { Child(net.minecraft.data.PackOutput o, net.minecraftforge.common.data.ExistingFileHelper f){super(o,f);} }",
            "package example; class Unknown { static class Icons {} }",
            "package net.minecraft.data; class DataGenerator {}",
            "package test; class Delayed { Object x = Icons::new; }",
            "package test; class Extra { void run(){ gen.addProvider(true, other); } }",
        )) {
            java("test/Peer", peer)
            held()
        }
    }

    @Test fun keepTheOtherProviderOnItsOriginalRoot() {
        val server = "if (event.includeServer()) gen.addProvider(true, new Other(out));"
        write(collect = launcher.replace("if (event.includeClient())", server+"\n        if (event.includeClient())"))
        val sibling = """
            package test;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            class Other extends RecipeProvider {
                Other(PackOutput output) { super(output); }
            }
        """.trimIndent()
        java("test/Other", sibling.replace("Other(PackOutput", "public String getName() { return \"Laboratory equipment\"; } Other(PackOutput"))
        held()
        java("test/Other", sibling)
        assertEquals(2, owner.apply(root).changes.size)
        val host = root.resolve("src/main/java/test/Collect.java").readText()
        assertTrue(server in host && "PackOutput out = gen.getPackOutput();" in host && "new Icons(gen, files)" in host)
        assertEquals(sibling, root.resolve("src/main/java/test/Other.java").readText())
    }

    @Test fun twoDefaultItemProvidersMustNotShareTheSameHashCache() {
        val standard = model.lineSequence().filterNot { "getName" in it }.joinToString("\n")
            .replace("public class Icons", "public final class Icons").replace("Labels.DOMAIN","\"lab\"")
        write(standard, launcher.replace("if (event.includeClient())", "gen.addProvider(true, new Tiles(out, files)); if (event.includeClient())"))
        val second = standard.replace("Icons", "Tiles")
        java("test/Tiles", second)
        assertEquals(Forge1192ItemModelNames.ID, owner.analyze(root).refusals.single().ruleId)
        held()
        java("test/Tiles", second.replace("\"lab\"", "\"lab2\""))
        val result = owner.apply(root)
        assertEquals(4, result.changes.size)
        assertEquals(2, result.acceptedMatches.size)
    }
}
