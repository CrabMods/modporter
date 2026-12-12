package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeModelResourceArgumentsTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val rule = "forge-typed-model-resource-arguments"
    private val fixture = """
        package art;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraftforge.client.model.generators.ItemModelProvider;
        import net.minecraftforge.common.data.ExistingFileHelper;
        public final class Cards extends ItemModelProvider {
            static final String SPACE = "minecraft";
            public Cards(DataGenerator g, ExistingFileHelper h) { super(g, "samples", h); }
            @Override protected void registerModels() {
                withExistingParent("fold", new ResourceLocation(SPACE, /* builtin */ "item/generated"))
                    .texture("layer0", new net.minecraft.resources.ResourceLocation(Cards.SPACE, "item/paper"))
                    .texture("particle", "#layer0");
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private fun write(text: String, name: String = "art/Cards.java"): Path {
        val file = root.resolve(name)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }
    private fun pass(): ForgeStaticResourceKeys {
        val old = System.getProperty("modporter.test.modelOldManifest")
        val target = System.getProperty("modporter.test.modelTargetManifest")
        assumeTrue(old != null && target != null, "Both named model compiler manifests are required")
        fun sha(path: String) = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(path)))
        )
        val evidence = listOf(sha(requireNotNull(old)), old, sha(requireNotNull(target)), target)
        return ForgeStaticResourceKeys(evidence.joinToString("\t"), models = true)
    }
    private fun expected(before: String): String {
        val factory = "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("
        return before.replace("new ResourceLocation(", factory).replace("new net.minecraft.resources.ResourceLocation(", factory)
    }
    @Test fun profileCannotGuessOrMixInputs() {
        val p = write(fixture)
        for (pass in listOf(ForgeStaticResourceKeys("", models = true), ForgeStaticResourceKeys("bad", true, true))) {
            assertEquals(setOf(rule), pass.registeredRuleIds)
            assertEquals(rule, pass.apply(project).refusals.single().ruleId)
            assertEquals(fixture, Files.readString(p))
        }
    }
    @Test fun bothFactoriesKeepEvaluationSitesTriviaAndStringAlias() {
        val p = write(fixture)
        val pass = pass()
        val dry = pass.analyze(project)
        assertTrue(dry.refusals.isEmpty(), dry.refusals.toString())
        assertEquals(listOf(rule, rule), dry.acceptedMatches)
        assertEquals(fixture, Files.readString(p))
        val applied = pass.apply(project)
        assertEquals(1, applied.changes.size)
        assertEquals(dry.acceptedMatches, applied.acceptedMatches)
        assertEquals(expected(fixture), Files.readString(p))
        val already = pass.analyze(project)
        assertTrue(already.refusals.isEmpty() && already.changes.isEmpty())
    }
    @Test fun parentAndTextureInsideBlockStateCallback() {
        val text = fixture.replace("ItemModelProvider", "BlockStateProvider")
            .replace("registerModels()", "registerStatesAndModels()")
            .replace("withExistingParent(", "models().withExistingParent(")
            .replace("item/generated", "block/cube_all").replace("item/paper", "block/bricks")
        val p = write(text)
        val result = pass().apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(listOf(rule, rule), result.acceptedMatches)
        assertEquals(expected(text), Files.readString(p))
    }
    @Test fun oneUnaccountedKeyCannotPartiallyPublishAnotherClass() {
        val unchanged = write(fixture)
        val pass = pass()
        for (value in listOf(
            "new ResourceLocation(System.getProperty(\"space\"), \"slot\")",
            "new ResourceLocation(((Other)null).SPACE, \"slot\")",
            "new ResourceLocation(\"abc:slot\")", "new ResourceLocation(\"UPPER\", \"slot\")",
            "new ResourceLocation(\"abc\", \"slot\") {}", "new /*keep*/ ResourceLocation(\"abc\", \"slot\")",
            "(true ? new ResourceLocation(\"abc\", \"slot\") : null)"
        )) {
            val text = fixture.replace("Cards", "Other")
                .replace("new ResourceLocation(SPACE, /* builtin */ \"item/generated\")", value)
            val p = write(text, "art/Other.java")
            val result = pass.apply(project)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), value)
            assertEquals(text, Files.readString(p))
            assertEquals(fixture, Files.readString(unchanged))
        }
    }
    @Test fun authoredOverrideOrUnrelatedCallbackCannotBind() {
        val pass = pass()
        val callback = "@Override protected void registerModels()"
        for (before in listOf(
            fixture.replace(callback, """
                @Override public net.minecraftforge.client.model.generators.ItemModelBuilder
                withExistingParent(String path, ResourceLocation p) { return super.withExistingParent(path, p); }
                $callback
            """.trimIndent()),
            fixture.replace(callback, "$callback { nested(); } private void nested()"),
            fixture.replace(callback, "private static final Object net = new Object(); $callback"),
            fixture.replace(callback, "static final ResourceLocation EXTRA = new ResourceLocation(\"a\", \"b\"); $callback")
        )) {
            val p = write(before)
            val result = pass.apply(project)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), before)
            assertEquals(before, Files.readString(p))
        }
    }
    @Test fun twoReferencesOneCheckedAllocationInAnotherFile() {
        val keys = """
            package art;
            import net.minecraft.resources.ResourceLocation;
            final class Keys {
                static final ResourceLocation SHEET = new ResourceLocation("minecraft", "item/paper");
            }
        """.trimIndent()
        val p = write(keys, "art/Keys.java")
        val model = fixture.replace("new net.minecraft.resources.ResourceLocation(Cards.SPACE, \"item/paper\")",
            "Keys.SHEET").replace("\"#layer0\"", "Keys.SHEET")
        val q = write(model)
        val pass = pass()
        for (ref in listOf("((Keys)null).SHEET", "Keys.SHEET")) {
            val current = model.replace("Keys.SHEET", ref)
            write(current)
            val result = pass.apply(project)
            if (ref == "Keys.SHEET") {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                assertEquals(listOf(rule, rule), result.acceptedMatches)
                assertEquals(expected(keys), Files.readString(p))
                assertEquals(expected(model), Files.readString(q))
            } else {
                assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
                assertEquals(keys, Files.readString(p))
                assertEquals(current, Files.readString(q))
            }
        }
    }
    @Test fun sameSpellingsAreNotOwners() {
        val src = """
            package user;
            class ResourceLocation { ResourceLocation(String a, String b) {} }
            class Other {
                void texture(String slot, ResourceLocation id) {}
                void registerModels() { texture("slot", new ResourceLocation("abc", "def")); }
            }
        """.trimIndent()
        val p = write(src, "user/Other.java")
        val result = pass().apply(project)
        assertTrue(result.refusals.isEmpty() && result.changes.isEmpty())
        assertEquals(src, Files.readString(p))
    }
}
