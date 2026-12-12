package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportModelLightTest {
    @TempDir lateinit var root: Path
    private val pkg = "example.assets.builders"
    private val target = "net.minecraft.client.renderer.block.model.BlockModel"
    private val base get() = root.resolve("src/main/java/" + pkg.replace('.', '/'))
    private val pass = BackportIdentifierPass()

    private fun generated(name: String) =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")).use {
            it.bufferedReader().readText().replace("\r\n", "\n").replace("@PACKAGE@", pkg)
        }

    private fun write(path: Path, text: String): Path {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return path
    }

    // Preserve the SPDX comment verbatim.
    private fun targetIdentifiers(input: String) = input.substringBefore("package ") +
        "package " + input.substringAfter("package ").replace("Identifier", "ResourceLocation")

    private fun writer(packageName: String=pkg) = """
        package $packageName;
        import com.google.gson.JsonObject;
        abstract class Example extends ModelBuilder<Example> {
            Example(net.minecraft.resources.Identifier id) { super(id); }
            @Override public JsonObject toJson() {
                JsonObject geometry = new JsonObject();
                if (guiLightName() != null) geometry.addProperty("gui_light", guiLightName());
                return geometry;
            }
        }
    """.trimIndent()

    private fun model(eol: String = "\n"): Path {
        write(base.resolve("Writer.java"), writer().replace("\n", eol))
        write(base.resolve("ModelFile.java"), generated("ModelFile").replace("\n", eol))
        return write(base.resolve("ModelBuilder.java"), generated("ModelBuilder").replace("\n", eol))
    }

    @Test fun movesOnlyNativeTypesAndRetainsTheRawValueAndFluentSurface() {
        for (eol in listOf("\n", "\r\n", "\r")) {
            val path = model(eol)
            val input = Files.readString(path)
            val expected = targetIdentifiers(input)
                .replace(NeoBackportModelLight.SOURCE, target)
                .replace("UnbakedModel.GuiLight", "BlockModel.GuiLight")
            val plan = pass.analyze(root)
            assertTrue(plan.errors.isEmpty(), plan.errors.toString())
            assertEquals(3, plan.changes.size)
            assertEquals(input, Files.readString(path))
            val result = pass.apply(root)
            assertTrue(result.errors.isEmpty(), result.errors.toString())
            assertEquals(expected, Files.readString(path))
            val again = pass.apply(root)
            assertTrue(again.errors.isEmpty() && again.changes.isEmpty())
        }
    }

    @Test fun retainsFinalStringConsumerAndUnrelatedReflection() {
        val original = """
            package $pkg;
            abstract class Derived extends ModelBuilder<Derived> {
                Derived(net.minecraft.resources.Identifier id) { super(id); }
                String light() { return guiLightName(); }
                Object other(Class<?> type) throws Exception { return type.getDeclaredMethod("use"); }
            }
        """.trimIndent()
        val path = write(base.resolve("Derived.java"), original)
        model()
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertEquals(original.replace("Identifier", "ResourceLocation"), Files.readString(path))
    }

    @Test fun rejectsBaseOrSetterDriftAtomically() {
        val path = model()
        val file = base.resolve("ModelFile.java")
        val original = Files.readString(path)
        val parent = Files.readString(file)
        for ((edited, modified) in listOf(
            path to original.replace("this.guiLight = light;", "this.guiLight = null;"),
            path to original.replace("guiLight.getSerializedName()", "guiLight.name()"),
            path to original.replace("extends ModelFile", "extends AnotherFile"),
            file to parent.replace("public class ModelFile {", "public class ModelFile { class BlockModel {}")
        )) {
            model()
            write(edited, modified)
            val plan = pass.apply(root)
            assertTrue(plan.errors.any { "Model GuiLight" in it }, plan.errors.toString())
            assertEquals(if (edited == path) modified else original, Files.readString(path))
            assertEquals(if (edited == file) modified else parent, Files.readString(file))
        }
    }

    @Test fun holdsUnprovenBindingsCallersAndUnaccountedSources() {
        val path = model()
        val original = Files.readString(path)
        for (src in listOf(
            "package $pkg; class ModelBuilder {}",
            "package $pkg; class ModelFile {}",
            "package $pkg; class BlockModel {}",
            "package net.minecraft.client.renderer.block.model; class BlockModel\$GuiLight {}",
            "package net.minecraft.client.resources.model; interface UnbakedModel {}",
            "package other; class Reader { Object get() { return builder.guiLight; } }",
            "package other; class Use { void test() { builder.guiLight(null); } }",
            "package other; class Type { Object stored = builder::guiLight; }",
            "package other; class Indirect { Object test() { return type.getDeclaredMethod(name); } }",
            "package other; class Ref { String name = \"guiLight\"; }",
            "package other; class Ref { Object method = type::getDeclaredField; }",
            "package other; class Escape { Object field = builder.gui\\u004cight; }"
        )) {
            write(root.resolve("src/main/java/other/Check.java"), src)
            val result = pass.apply(root)
            assertTrue(result.errors.any { "Model GuiLight" in it }, src)
            assertEquals(original, Files.readString(path))
        }
        write(root.resolve("src/main/java/other/Check.java"), "package other; class Check {}")
        write(root.resolve("src/main/kotlin/other/Sibling.kt"), "package other")
        assertTrue(pass.apply(root).errors.isNotEmpty())
        assertEquals(original, Files.readString(path))
    }

    @Test fun rejectsUnparsedPackageSegmentsAndNonMainCallers() {
        val owner = model()
        val original = Files.readString(owner)
        for (sibling in listOf("main/java/other/run", "main/java/build", "main/java/out", "test/java/a", "main/resources/aux")) {
            val rogue = write(root.resolve("src/$sibling/Extra.java"), "package extra; class Extra {}")
            val denied = pass.apply(root)
            assertTrue(denied.errors.any { "Model GuiLight" in it }, sibling)
            assertEquals(original, Files.readString(owner))
            Files.delete(rogue)
        }
        assertTrue(pass.analyze(root).errors.isEmpty())
    }

    @Test fun acceptsOnlyDisjointBlockAndFluidLookups() {
        val render = pkg.removeSuffix(".datagen") + ".client.render"
        val r = root.resolve("src/main/java/" + render.replace('.', '/'))
        val owner = model()
        val original = Files.readString(owner)
        val shapeName = "public static boolean entityBlockAnimated"
        val generatedShape = generated("LegacyBlockLayers").substringAfter(shapeName).substringBefore("\n    }")
        val shape = "package $render;\nimport net.minecraft.world.level.block.state.BlockState;\nimport java.lang.reflect.Method;\nclass LegacyBlockLayers {\n    $shapeName$generatedShape\n    }\n}\n"
        val fluid = generated("LegacyClientFluidTypeExtensions").replace("package $pkg;", "package $render;")
        val layers = write(r.resolve("LegacyBlockLayers.java"), shape)
        val extensions = write(r.resolve("LegacyClientFluidTypeExtensions.java"), fluid)
        val getter = "package $render; class Fields { Object bind(String name) throws Exception { " +
            "return java.lang.String.class.getDeclaredField(name); } }"
        val prop = write(r.resolve("Fields.java"), getter)
        write(r.resolve("Other.java"), "package $render; import $target; class Other { BlockModel model; }")
        for ((edited, modified) in listOf(
            prop to getter.replace("java.lang.String.class", "$pkg.ModelBuilder.class"),
            layers to shape.replace("getRenderShape", "guiLight"),
            layers to shape.replace("state.getBlock().getClass()", "$pkg.ModelBuilder.class"),
            extensions to fluid.replace("this.call(\"getTintColor\"", "this.call(name")
        )) {
            val before = Files.readString(edited)
            assertTrue(before != modified)
            write(edited, modified)
            val denied = pass.apply(root)
            assertTrue(denied.errors.any { "Model GuiLight" in it }, denied.errors.toString())
            assertEquals(original, Files.readString(owner))
            write(edited, before)
        }
        val plan = pass.analyze(root)
        assertTrue(plan.errors.none { "Model GuiLight" in it }, plan.errors.toString())
        assertTrue(plan.changes.any { it.file == owner && "BlockModel.GuiLight" in it.after })
    }

    @Test fun acceptsRelocatedRenamedAndIndependentlyFormattedModels() {
        fun renamed(s: String) = s.replace("ModelBuilder", "StyleWriter").replace("ModelFile", "Asset")
            .replace("guiLightName", "saveShade").replace("guiLight", "shade")
            .replace("protected UnbakedModel.GuiLight", "protected /* trivia */ UnbakedModel.GuiLight")
            .replace("T self()", "T instance()").replace("return self();", "return instance();")
        write(base.resolve("Asset.java"), renamed(generated("ModelFile")))
        write(base.resolve("Sink.java"), renamed(writer()))
        val path = write(base.resolve("StyleWriter.java"), renamed(generated("ModelBuilder")) + "// unrelated revision\n")
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val output = Files.readString(path)
        assertTrue("BlockModel.GuiLight shade" in output && "shade.getSerializedName()" in output)
        assertTrue("/* trivia */" in output && "// unrelated revision" in output)
    }

    @Test fun requiresATypedNullPreservingWriter() {
        val owner = model()
        val original = Files.readString(owner)
        val consumer = base.resolve("Writer.java")
        for (s in listOf(
            writer().replace("gui_light", "other"),
            writer().replace("guiLightName() != null", "guiLightName() == null"),
            writer().replace(", guiLightName()", ", \"side\""),
            writer().replace("import com.google.gson.JsonObject", "import shadow.JsonObject"),
            writer().replace("extends ModelBuilder<Example>", "extends Unrelated<Example>"),
            writer().replace("return geometry;", "return new JsonObject();"),
            writer().replace("return geometry;", "geometry.addProperty(\"gui_light\", \"not bound\"); return geometry;"),
            "package $pkg; class Different {}"
        )) {
            write(consumer,s)
            val result = pass.apply(root)
            assertTrue(result.errors.any { "Model GuiLight" in it },s)
            assertEquals(original, Files.readString(owner))
        }
    }

    @Test fun rejectsValueLeaksAndIndirectBridgeAccess() {
        val path = model()
        val original = Files.readString(path)
        val fields = listOf(
            "UnbakedModel.GuiLight read() { return guiLight; }",
            "Object leak() { return this::guiLight; }",
            "Object leak() { return guiLight; }",
            "String lookupName = \"guiLight\";",
            "Object lookup = Class.forName(name);",
            "Object value = UnbakedModel.class;",
            "Object inherited = BlockModel.class;"
        )
        for (member in fields) {
            val altered = original.replace("protected ModelBuilder(", member + "\n    protected ModelBuilder(")
            write(path,altered)
            val denied = pass.apply(root)
            assertTrue(denied.errors.any { "Model GuiLight" in it }, member)
            assertEquals(altered, Files.readString(path))
        }
        write(path,original)
        val fluid = generated("LegacyClientFluidTypeExtensions").replace("package $pkg;", "package extensions;")
        write(root.resolve("src/main/java/extensions/Access.java"),fluid)
        write(root.resolve("src/main/java/extra/Use.java"),"""
            package extra;
            class Use {
                Object reflect(Class<?> type) throws ReflectiveOperationException {
                    return type.getDeclaredMethod("call", String.class, Class[].class, Object[].class);
                }
            }
        """.trimIndent())
        val result = pass.apply(root)
        assertTrue(result.errors.any { "Model GuiLight" in it }, result.errors.toString())
        assertEquals(original, Files.readString(path))
    }

    @Test fun unrelatedImportsAloneAreNotCandidates() {
        val source = "package $pkg; import net.minecraft.client.resources.model.UnbakedModel; class Other { UnbakedModel model; }"
        write(base.resolve("Other.java"), source)
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty() && plan.changes.isEmpty())
    }
}
