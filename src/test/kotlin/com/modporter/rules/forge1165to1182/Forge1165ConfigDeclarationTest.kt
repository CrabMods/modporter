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

class Forge1165ConfigDeclarationTest {
    @TempDir lateinit var root: Path
    private val profile = Forge1165ConfigListenerPass.declarationsProfile
    private val project get() = root.resolve("project")
    private val folder get() = project.resolve("src/main/java/example")
    private val src get() = folder.resolve("Settings.java")
    private val text = """
        package example;
        import net.minecraftforge.common.ForgeConfigSpec;
        import org.apache.commons.lang3.tuple.Pair;
        public class Settings {
            static {
                final Pair<Root, ForgeConfigSpec> cfg = new ForgeConfigSpec.Builder().configure(Root::new);
            }
            public static class Root {
                public final ForgeConfigSpec.BooleanValue enabled;
                public final Nested left, right;
                public Root(ForgeConfigSpec.Builder b) {
                    this.enabled = b.comment("").define("enabled", true);
                    this.left = new Nested(b, "first");
                    this.right = new Nested(b, "second");
                }
            }
            public static class Nested {
                public final ForgeConfigSpec.BooleanValue valid;
                public Nested(ForgeConfigSpec.Builder b, String path) {
                    b.comment("").push(path);
                    this.valid = b.comment("Keep").define("flag", true);
                    b.pop();
                }
            }
            static class Other {
                String comment(String s) { return s; }
                String keep() { return comment(""); }
            }
        }
    """.trimIndent()

    private fun inputs(): List<String> {
        val names = listOf("old", "target", "oldBus", "targetBus", "targetForge", "targetLanguage",
            "oldCore", "newCore", "oldLang", "newLang", "oldGuava", "newGuava")
        val supplied = names.map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(supplied.all { it != null }, "Ordered original Forge, EventBus, language and config components required")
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

    @Test fun freshBuildersOnlyGetTheNativeFallbackAndPublicConstructorsKeepTheOriginalArgument() {
        install()
        val preview = run(true)
        assertEquals(text, Files.readString(src))
        val result = run()
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        assertEquals(1, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        val changed = Files.readString(src)
        for (part in listOf(
            "configure(__mpConfigBuilder -> new Root(__mpConfigBuilder, \"No comment\"))",
            "public Root(ForgeConfigSpec.Builder b) {", "this(b, \"\");", "this(b, path, \"\");",
            "private Nested(ForgeConfigSpec.Builder b, String path, java.lang.String __mpConfigComment)",
            "this.enabled = b.comment(__mpConfigComment).define(\"enabled\", true);",
            "this.left = new Nested(b, \"first\", __mpConfigComment);",
            "this.right = new Nested(b, \"second\", __mpConfigComment);",
            "b.comment(__mpConfigComment).push(path);", "b.comment(\"Keep\").define(\"flag\", true);",
            "return comment(\"\");"
        )) assertTrue(changed.contains(part), part)
        val again = run()
        assertEquals(0, again.totalErrors + again.totalSkipped + again.totalChanges)
        assertEquals(changed, Files.readString(src))
    }

    @Test fun changingIdentifiersAndLineEndingsDoesNotChangeTheBinding() {
        val source = text.replace("Root", "Options").replace("Nested", "Group")
            .replace("first", "section_A").replace("second", "section_B").replace("\n", "\r\n")
        install(source)
        val result = run()
        assertEquals(1, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        val changed = Files.readString(src)
        assertTrue(changed.contains("new Options(__mpConfigBuilder, \"No comment\")"))
        assertTrue(changed.contains("new Group(b, \"section_B\", __mpConfigComment)"))
        assertFalse(changed.replace("\r\n", "").contains('\n'))
    }

    private fun refuse(variants: List<String>) {
        install()
        val other = folder.resolve("Alternative.java")
        val pack = project.resolve("src/main/resources/pack.mcmeta")
        Files.createDirectories(pack.parent)
        val original = """{"pack":{"pack_format":6,"description":"sample"}}"""
        Files.writeString(pack, original)
        val lang = pack.parent.resolve("assets/sample/lang/en_us.json")
        Files.createDirectories(lang.parent)
        val translated = """{"sample.greeting":"Hello"}"""
        Files.writeString(lang, translated)
        // Both files and pack must be independently eligible before each defect.
        Files.writeString(other, text.replace("Settings", "Alternative"))
        val eligible = run(true)
        assertEquals(0, eligible.totalErrors + eligible.totalSkipped)
        assertEquals(3, eligible.totalChanges)
        assertEquals(original, Files.readString(pack))
        for (item in variants) {
            assertNotEquals(text, item)
            val variant = item.replace("Settings", "Alternative")
            Files.writeString(other, variant)
            val result = run()
            assertEquals(0, result.totalChanges, variant)
            assertTrue(result.totalErrors + result.totalSkipped > 0, variant)
            assertEquals(text, Files.readString(src))
            assertEquals(variant, Files.readString(other))
            assertEquals(original, Files.readString(pack))
            assertEquals(translated, Files.readString(lang))
        }
    }

    @Test fun escapesAndNonStockReceiverHoldEveryFile() {
        val prefix = "this.enabled = b."
        refuse(listOf(
            text.replace("new ForgeConfigSpec.Builder()", "new ForgeConfigSpec.Builder() {}"),
            text.replace("static class Other", "static class Custom extends ForgeConfigSpec.Builder {} static class Other")
                .replace("new ForgeConfigSpec.Builder()", "new Custom()"),
            text.replace(prefix, "ForgeConfigSpec.Builder alias = b; this.enabled = alias."),
            text.replace(prefix, "b = new ForgeConfigSpec.Builder(); $prefix"),
            text.replace(prefix, "java.util.Objects.requireNonNull(b); $prefix"),
            text.replace(prefix, "b.comment(\"\"); $prefix"),
            text.replace("b.comment(\"Keep\")", "b.comment(path)"),
            text.replace("b.comment(\"\").push", "b.comment(new String(\"\")).push"),
            text.replace("new Nested(b, \"first\")", "new Nested(new ForgeConfigSpec.Builder(), \"first\")")
        ))
    }

    @Test fun ambiguousReferencesLookupAndUnreachableConstructorsHoldEveryFile() {
        val prefix = "public Root("
        val marker = "static class Other"
        refuse(listOf(
            text.replace(prefix, "@Deprecated public Root("),
            text.replace(prefix, "public Root(int unused) { this(new ForgeConfigSpec.Builder()); } public Root("),
            text.replace(marker, "static java.util.function.Function<ForgeConfigSpec.Builder, Root> extra = Root::new; $marker"),
            text.replace(marker, "static class Orphan { public Orphan(ForgeConfigSpec.Builder b) { b.pop(); } } $marker"),
            text.replace(marker, "static int __mpConfigComment; $marker"),
            text.replace(marker, "static int __mpConfigBuilder; $marker"),
            text.replace("this.enabled =", "Thread.currentThread().getStackTrace(); this.enabled ="),
            text.replace("this.enabled =", "new Throwable().printStackTrace(); this.enabled ="),
            text.replace(marker, "static Runnable observer = Thread::dumpStack; $marker"),
            text.replace("this.enabled =", "Root.class.getDeclaredConstructors(); this.enabled =")
        ))
    }

    @Test fun onlyAnExplicitDeclarationProfileWithAllPairsMayRewriteConstructors() {
        install()
        val roles = inputs()
        for (bad in listOf(roles.take(6), roles.dropLast(1), roles + roles.last(),
            roles.take(6) + roles.takeLast(6).reversed())) {
            val result = run(markers = bad)
            assertEquals(0, result.totalChanges)
            assertTrue(result.totalErrors + result.totalSkipped > 0)
            assertEquals(text, Files.readString(src))
        }
        // No listener: the earlier profile must leave all eleven named obligations in force.
        val noListener = run(mode = Forge1165ConfigListenerPass.contextProfile)
        assertEquals(0, noListener.totalErrors + noListener.totalChanges)
        assertEquals(11, noListener.totalSkipped)
        assertEquals(text, Files.readString(src))
        val handler = """
            package example;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.config.ModConfig;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            @Mod(Listener.ID)
            public class Listener {
                static final String ID = "config_listener";
                static int total;
                public Listener() {
                    FMLJavaModLoadingContext.get().getModEventBus().addListener(this::refresh);
                }
                private void refresh(ModConfig.ModConfigEvent evt) {
                    if (evt.getConfig().getModId().equals(ID)) { total++; }
                }
            }
        """.trimIndent()
        val peer = Files.writeString(folder.resolve("Listener.java"), handler)
        val result = run(mode = Forge1165ConfigListenerPass.contextProfile)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(1, result.totalChanges)
        assertEquals(handler.replace("ModConfig.ModConfigEvent", "net.minecraftforge.fml.event.config.ModConfigEvent"),
            Files.readString(peer))
        assertEquals(text, Files.readString(src))
    }
}
