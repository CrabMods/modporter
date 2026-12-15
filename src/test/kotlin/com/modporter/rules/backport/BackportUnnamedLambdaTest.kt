package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportUnnamedLambdaTest {
    @TempDir lateinit var root: Path
    private fun write(source: String, relative: String = "src/main/java/demo/F.java") = root.resolve(relative).also {
        Files.createDirectories(it.parent); Files.writeString(it, source)
    }

    @Test fun nameOnlyImplicitSlotsAndCarryExactBytesThroughTheTransaction() {
        val from = """
            // Keep _ -> text and (a, _) -> a
            package demo;
            import net.minecraft.resources.Identifier;
            class F {
                String tag = "_ -> ...";
                Identifier key;
                int modporterUnused0;
                int _value;
                java.util.function.BiFunction<Integer,Integer,Integer> both =
                    ( /*right*/ _, _ ) -> modporterUnused0;
                int read(int modporterUnused2) {
                    java.util.function.IntBinaryOperator op = (a, _) -> a + modporterUnused2;
                    java.util.function.IntBinaryOperator op2 = (_, b) -> b + _value;
                    java.util.function.IntSupplier make = () -> 1;
                    java.util.function.IntUnaryOperator op3 = _ -> make.getAsInt();
                    return op.applyAsInt(3, 8) + op2.applyAsInt(4, 9) + op3.applyAsInt(7);
                }
            }
        """.trimIndent().replace("                ", "\t").replace("\n", "\r\n") + "\r\n"
        val to = from.replace("Identifier", "ResourceLocation")
            .replace("/*right*/ _, _", "/*right*/ modporterUnused1, modporterUnused3")
            .replace("= (a, _)", "= (a, modporterUnused4)")
            .replace("= (_, b)", "= (modporterUnused5, b)")
            .replace("= _ -> make", "= modporterUnused6 -> make")
        val file = write(from)
        val pass = BackportIdentifierPass()
        val preview = pass.analyze(root)
        assertEquals(emptyList(), preview.errors)
        assertEquals(from, Files.readString(file))
        val change = preview.changes.single()
        assertEquals(Confidence.HIGH, change.confidence)
        assertEquals(from, change.before)
        assertEquals(to, change.after)
        assertTrue(change.description.contains("unused lambda"))
        assertEquals(preview, pass.apply(root))
        assertEquals(to, Files.readString(file))
        assertTrue(pass.analyze(root).changes.isEmpty())
    }

    @Test fun nestedAndRepeatedNamesNeverCaptureOneAnother() {
        val source = "class F { java.util.function.Function<Integer, java.util.function.IntUnaryOperator>" +
            " f = _ -> (_) -> modporterUnused1; int modporterUnused1 = 9; }\n"
        val f = write(source, "src/data/java/demo/F.java")
        val planned = BackportIdentifierPass().analyze(root)
        assertTrue(planned.errors.isEmpty(), planned.errors.toString())
        assertEquals(source.replace("_ -> (_)","modporterUnused0 -> (modporterUnused2)"), planned.changes.single().after)
        assertEquals(source, Files.readString(f))
    }

    @Test fun noTextualUnderscoreRule() {
        val quotes = "\"\"\""
        val original = "class F { String a = \"_ ->\"; String b = " + quotes + "\n" +
            "    (_, _) -> 7\n    " + quotes + ";\n char c = '_'; // hello _ ->\n" +
            "    int ø_ = 0; Object _key; Object v_3; /* _ */ }\n"
        assertEquals(original, NeoBackportUnnamedLambda.lower(original))
        write(original)
        assertEquals(0, BackportIdentifierPass().apply(root).changeCount)
    }

    @Test fun unsupportedRolesCannotHideInsideAnOtherwiseApplicableFile() {
        val f = write("class F { java.util.function.IntUnaryOperator ok = _ -> 2; }")
        val original = Files.readString(f)
        for (extra in listOf(
            "int _;", "void other(){ var _ = task(); }", "void other(int _) {}", "void other(){ int _ = 4; }",
            "void other(){ try{} catch (Exception _){} }",
            "Object x = a -> _;", "Object x = _ -> _;", "Object x = (int _) -> 2;",
            "Object x = (var _) -> 2;", "Object x = (a, int _) -> 2;",
            "Object x = (int a, _) -> 2;", "Object x = _ -> { return _; };",
            "int name = 0; // \\u0061\n", "int modporterUn\u200Bused1 = 0;"
        )) {
            val other = "class G { java.util.function.IntUnaryOperator also = _ -> 1; $extra }"
            val bad = write(other, "src/main/java/demo/G.java")
            val plan = BackportIdentifierPass().apply(root)
            assertTrue(plan.errors.isNotEmpty(), extra)
            assertEquals(original, Files.readString(f))
            assertEquals(other, Files.readString(bad))
        }
    }

    @Test fun aNamedParameterStillCannotHideAnAmbiguousNativeBinding() {
        val original = "import net.minecraft.resources.Identifier; class Identifier {" +
            " java.util.function.IntUnaryOperator fn = _ -> 1; }"
        val f = write(original)
        val plan = BackportIdentifierPass().apply(root)
        assertTrue(plan.errors.single().contains("Conflicting"), plan.errors.toString())
        assertEquals(original, Files.readString(f))
    }
    @Test fun `true loader composition uses the same raw preimage`() {
        val before = """
            package owner;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.common.Mod;
            @Mod(Example.ID)
            public final class Example {
                static final String ID = "example";
                public Example(IEventBus bus) {
                    if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() == net.neoforged.api.distmarker.Dist.CLIENT) bus.addListener(this::setup);
                }
                private void setup() {}
            }
        """.trimIndent()
        val sibling = "package owner; class Helper { java.util.function.IntUnaryOperator fn = _ -> 8; }"
        val file = write(before, "src/main/java/owner/Example.java")
        Files.writeString(file.resolveSibling("Helper.java"), sibling)
        val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-1.21.1"))
        val meta = root.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        Files.createDirectories(meta.parent)
        Files.writeString(meta, """
            license = "MIT"
            [[mods]]
            modId = "example"
            version = "1"
            [[dependencies.example]]
            modId = "neoforge"
            type = "required"
            versionRange = "[26.1.2.126,)"
            ordering = "NONE"
            side = "BOTH"
            [[dependencies.example]]
            modId = "minecraft"
            type = "required"
            versionRange = "[26.1.2]"
            ordering = "NONE"
            side = "BOTH"
        """.trimIndent() + "\n")
        Files.writeString(root.resolve("build.gradle"), "plugins { id('java') }\n")
        val metadata = BackportMetadataPass(route.source, route.target).analyze(root)
        val pass = BackportIdentifierPass().analyze(root)
        val composed = NeoBackportH1Java.plan(root, route.id, pass, metadata)
        assertTrue(composed.errors.isEmpty(), composed.errors.toString())
        assertEquals(2, composed.changes.size)
        assertEquals(sibling, composed.changes.single { it.file != file }.before)
        assertEquals(before.replace("getCurrent().getDist()", "getDist()"), composed.changes.single { it.file == file }.after)
        val incomplete = NeoBackportH1Java.plan(root, route.id, pass.copy(changes = emptyList()), metadata)
        assertTrue(incomplete.errors.isNotEmpty())
        val stale = pass.copy(changes = pass.changes.map { if (it.file == file) it else it.copy(after = it.before) })
        assertTrue(NeoBackportH1Java.plan(root, route.id, stale, metadata).errors.isNotEmpty())
        assertEquals(before, Files.readString(file))
        assertEquals(sibling, Files.readString(file.resolveSibling("Helper.java")))
    }
}
