package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportRecipeOutputIdTest {
    @TempDir lateinit var root: Path
    private val src get() = Files.createDirectories(root.resolve("src/main/java/example"))
    private val file get() = src.resolve("Names.java")
    private val create = "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, "
    private val pre = """
        package example;
        import net.minecraft.data.recipes.RecipeOutput;
        import net.minecraft.world.item.crafting.Recipe;
        import net.minecraft.resources.Identifier;
        import net.minecraft.advancements.AdvancementHolder;
    """.trimIndent()
    private val regular = pre + """
        class Names {
            void write(RecipeOutput sink, Identifier path, Recipe<?> entry, AdvancementHolder prior) {
                String keep = "sink.accept(...);";
                sink.accept(${create}path), entry, prior);
            }
        }
    """.trimIndent()
    private val handoff = pre + """
        final class Names {
            static final class Host {
                void visit(Identifier key) {
                    RecipeOutput next = new RecipeOutput() {
                        @Override public void accept(net.minecraft.resources.ResourceKey<Recipe<?>> id, Recipe<?> r, AdvancementHolder a) {}
                        private void emit(RecipeOutput parent, Recipe<?> value, AdvancementHolder previous) {
                            AdvancementHolder adjusted = previous;
                            if (previous == null) adjusted = null;
                            parent.accept(${create}key), value, adjusted);
                        }
                    };
                }
            }
        }
    """.trimIndent()
    private val builder = pre + """
        import recipes.Meal;
        public class Names {
            public void store(RecipeOutput output, Identifier path) {
                Names.Handoff h = new Names.Handoff(path);
                output.accept(${create}h.read()), h.payload, null);
            }
            public static class Handoff {
                private final Identifier key;
                private final Meal payload = new Meal();
                public Handoff(Identifier path) { this.key = path; }
                public Identifier read() { return this.key; }
            }
        }
    """.trimIndent()
    private fun recipes() {
        val recipes = Files.createDirectories(src.resolveSibling("recipes"))
        Files.writeString(recipes.resolve("Meal.java"),
            "package recipes; import parents.Parent; public class Meal extends Parent {}")
        Files.createDirectories(src.resolveSibling("parents"))
        Files.writeString(src.resolveSibling("parents/Parent.java"),
            "package parents; import net.minecraft.world.item.crafting.Recipe; public abstract class Parent implements Recipe<Object> {}")
    }

    private fun analyze(source: String) = Files.writeString(file,source).let { BackportIdentifierPass().analyze(root) }

    private fun positive(input: String, expression: String) {
        val key = create + expression + ")"
        val expected = input.replace("Identifier","ResourceLocation").replace(key, key + ".location()")
        assertNotEquals(input.replace("Identifier","ResourceLocation"),expected)
        val plan = analyze(input)
        assertEquals(emptyList(),plan.errors)
        assertEquals(emptyList(),plan.skipped)
        assertEquals(input,Files.readString(file))
        assertEquals(NeoBackportRecipeOutputId.SECTION,plan.notes.single().section)
        assertTrue("callback declarations" in plan.notes.single().text)
        assertEquals(Confidence.HIGH,plan.changes.single().confidence)
        assertEquals(expected,plan.changes.single().after)
        assertEquals(expected,BackportIdentifierPass().apply(root).changes.single().after)
        assertEquals(expected,Files.readString(file))
        assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
    }

    private fun refuse(text: String) {
        val plan = analyze(text)
        assertEquals(text,Files.readString(file))
        assertTrue(plan.notes.none { it.section == NeoBackportRecipeOutputId.SECTION },text)
        plan.changes.forEach { assertFalse(").location()" in it.after,text) }
    }

    @Test fun retainAllThreeArgumentsAndOriginalEvaluation() = positive(regular,"path")
    @Test fun keepTriviaAndDoNotNormalizeSource() = positive(
        regular.replace("path),", "/* comment */ path /**/),").replace("\n","\r\n\t"), "/* comment */ path /**/")
    @Test fun keepEnclosingDeclarationsAndAdvancementForwarding() = positive(handoff,"key")
    @Test fun acceptNullAdvancementNotNullIdentifier() = positive(regular.replace("entry, prior);","entry, null);"),"path")
    @Test fun directlyConstructedCarrierKeepsItsGetterAndPayload() {
        recipes()
        positive(builder,"h.read()")
    }
    @Test fun rejectForeignFactoryRegistryOrPayloadShape() {
        listOf(
            regular.replace("Registries.RECIPE","Registries.ITEM"),
            regular.replace("Registries.RECIPE","Registries.RECIPE_TYPE"),
            regular.replace("Registries.RECIPE","Registries.get()"),
            regular.replace("ResourceKey.create","ResourceKey.fake"),
            regular.replace("ResourceKey.create","ResourceKey.<Object>create"),
            regular.replace("ResourceKey.create","ResourceKey.Factory.create"),
            regular.replace("path),","null),"),
            regular.replace("path),","readPath()),"),
            regular.replace("path),","this.path),"),
            regular.replace("path),","path, path),"),
            regular.replace("entry, prior);","entry, prior, more);"),
            regular.replace("entry, prior);","entry, prior());"),
            regular.replace("Recipe<?> entry","Object entry"),
            regular.replace("AdvancementHolder prior","Object prior"),
            regular.replace("sink.accept","consumer().accept"),
            regular.replace("sink.accept","sink.<Object>accept"),
            regular.replace("sink.accept","sink.save")
        ).forEach(::refuse)
    }
    @Test fun rejectShadowingAndUnownedDispatch() {
        listOf(
            regular.replace("net.minecraft.data.recipes.RecipeOutput","somewhere.RecipeOutput"),
            regular.replace("RecipeOutput sink","Other sink"),
            regular.replace("class Names {","class Names { int net;"),
            regular.replace("class Names {","class Names { class RecipeOutput {}"),
            regular.replace("class Names {","class Names { static class net {}"),
            regular.replace("class Names {","class Names<net> {"),
            regular.replace("class Names {","class Names extends Other {"),
            regular.replace("class Names {","class Names implements Other {"),
            regular.replace("class Names {","import static elsewhere.Fake.*; class Names {"),
            regular.replace("class Names {","import elsewhere.net; class Names {"),
            regular.replace("class Names {","import elsewhere.*; class Names {"),
            regular.replace("net.minecraft.world.item.crafting.Recipe;","somewhere.Recipe;"),
            regular.replace("net.minecraft.advancements.AdvancementHolder;","somewhere.AdvancementHolder;"),
            regular.replace("void write", "void writeOther(){ } <RecipeOutput> void write"),
            regular.replace("RecipeOutput sink,", "RecipeOutput sink, int net,"),
            regular.replace("Identifier path", "Object path"),
            regular.replace("sink.accept","Runnable callback = () -> sink.accept")
        ).forEach(::refuse)
    }
    @Test fun rejectUnprovenCapturedOrAnonymousScope() {
        listOf(
            handoff.replace("new RecipeOutput()", "new Other()"),
            handoff.replace("private void emit","public void emit"),
            handoff.replace("new RecipeOutput() {","new RecipeOutput() { private Identifier key;"),
            handoff.replace("void visit(Identifier key)","void visit(Object key)"),
            handoff.replace("AdvancementHolder adjusted =", "Object adjusted ="),
            handoff.replace("Recipe<?> value", "Object value"),
            handoff.replace("RecipeOutput parent","Other parent")
        ).forEach(::refuse)
    }
    @Test fun rejectUnboundOrOverridableResultCarrierInputs() {
        recipes()
        listOf(
            builder.replace("new Names.Handoff(path);","new Names.Handoff(path) {};"),
            builder.replace("Handoff(path);","Handoff(other);"),
            builder.replace("Handoff(path);","Handoff(path,path);"),
            builder.replace("private final Identifier","private Identifier"),
            builder.replace("private final Meal","private Meal"),
            builder.replace("static class Handoff {","static class Handoff extends Other {"),
            builder.replace("this.key = path","this.key = other"),
            builder.replace("return this.key;","return other();"),
            builder.replace("h.read()","h.read(1)"),
            builder.replace("h.read()","other.read()"),
            builder.replace("h.payload","other.payload"),
            builder.replace("h.payload","h.payload()"),
            builder.replace("public Identifier read()","public Identifier read(int n){return this.key;} public Identifier read()"),
            builder.replace("public class Names","class Meal {} public class Names"),
            builder.replace("Meal payload = new Meal()","Meal payload = new Other()")
        ).forEach(::refuse)
    }
    @Test fun rejectUnknownOrForeignProjectRecipe() {
        refuse(builder)
        recipes()
        val base = src.resolveSibling("parents/Parent.java")
        val good = Files.readString(base)
        Files.writeString(base,good.replace("net.minecraft.world.item.crafting.Recipe","fake.Recipe"))
        refuse(builder)
        Files.writeString(base,good.replace("Parent implements","Parent extends Unknown implements"))
        refuse(builder)
        Files.writeString(base,good.replace("class Parent", "class Parent<Recipe>"))
        refuse(builder)
    }
    @Test fun rejectUnownedNativeAndHiddenSources() {
        val other = src.resolve("Shadow.java")
        Files.writeString(other, "package example; class net {}")
        refuse(regular)
        Files.writeString(other,"package net.minecraft.resources; class Fake {}")
        refuse(regular)
        Files.writeString(other,"package unrelated; class Another {}")
        Files.writeString(src.resolve("Hidden.kt"),"class Unknown")
        refuse(regular)
    }
}
