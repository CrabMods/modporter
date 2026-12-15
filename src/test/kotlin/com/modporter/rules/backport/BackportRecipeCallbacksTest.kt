package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportRecipeCallbacksTest {
    @TempDir lateinit var root: Path
    private val source = """
        package kitchen;
        import net.minecraft.advancements.AdvancementHolder;
        import net.minecraft.data.recipes.RecipeOutput;
        import net.minecraft.advancements.Advancement;
        import net.minecraft.world.item.crafting.Recipe;
        import net.neoforged.neoforge.common.conditions.ICondition;
        import net.minecraft.resources.Identifier;
        import java.util.List;
        import java.util.ArrayList;
        import java.util.function.Consumer;
        public final class Named {
            public static final class Group {
                private final List<ICondition> filters = new ArrayList<>();
                private final List<Consumer<RecipeOutput>> workers = new ArrayList<>();
                private Identifier goal;
                public void emit(RecipeOutput destination,Identifier name) {
                    RecipeOutput filtered = destination.withConditions(filters.toArray(ICondition[]::new));
                    RecipeOutput redirect = new RecipeOutput() {
                        @Override public void accept(net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> token,
                            Recipe<?> entry,AdvancementHolder step) {
                            net.minecraft.resources.Identifier ignored = token.identifier();
                            put(filtered,entry,step);
                        }
                        @Override public void accept(net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> token,
                            Recipe<?> entry,AdvancementHolder step,ICondition... additional) {
                            net.minecraft.resources.Identifier ignored = token.identifier();
                            RecipeOutput wrapped = additional.length == 0 ? filtered : filtered.withConditions(additional);
                            put(wrapped,entry,step);
                        }
                        private void put(RecipeOutput wrapped,Recipe<?> entry,AdvancementHolder step) {
                            AdvancementHolder adjusted = step;
                            if (goal != null && step != null) {
                                adjusted = new AdvancementHolder(goal, step.value());
                            }
                            wrapped.accept(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, name),entry,adjusted);
                        }
                        @Override public Advancement.Builder advancement() {return filtered.advancement();}
                        @Override public void includeRootAdvancement() {throw new UnsupportedOperationException("no implicit root");}
                    };
                    for(Consumer<RecipeOutput> worker: workers) {worker.accept(redirect);}
                }
            }
        }
    """.trimIndent()+"\n"
    private val src get() = Files.createDirectories(root.resolve("src/main/java/kitchen"))
    private val file get() = src.resolve("Named.java")

    private fun analyze(code: String) =
        Files.writeString(file,code).let { BackportIdentifierPass().analyze(root) }

    private fun positive(text: String) {
        val plan = analyze(text)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertTrue(plan.skipped.isEmpty())
        assertEquals(text,Files.readString(file))
        val change = plan.changes.single()
        assertEquals(Confidence.HIGH,change.confidence)
        assertEquals(1,plan.notes.count { it.section == NeoBackportResourceKey.SECTION })
        assertEquals(1,plan.notes.count { it.section == NeoBackportRecipeOutputId.SECTION })
        val note = plan.notes.single { it.section == NeoBackportRecipeCallbacks.SECTION }
        assertTrue(note.text.endsWith(NeoBackportRecipeCallbacks.POLICY))
        val next = change.after
        assertEquals(2,next.split("public void accept(ResourceLocation token,").size - 1)
        assertEquals(2,next.split("public void accept(net.minecraft.resources.ResourceKey<").size - 1)
        assertEquals(2,next.split("ignored = token.location();").size - 1)
        assertEquals(2,next.split("java.util.Objects.requireNonNull(token);").size - 1)
        assertEquals(1,next.split("ResourceKey.create(").size - 1)
        assertEquals(2,next.split("additional.length == 0 ? filtered : filtered.withConditions(additional)").size - 1)
        assertContains(next,"Registries.RECIPE, name).location(),entry,adjusted);")
        assertContains(next,"includeRootAdvancement() {throw new UnsupportedOperationException")
        assertFalse("@Override public void includeRootAdvancement" in next)
        assertFalse(".identifier()" in next)
        assertFalse("this.accept(" in next)
        if ("\r\n" in text) assertFalse('\n' in next.replace("\r\n",""))
        assertEquals(next,BackportIdentifierPass().apply(root).changes.single().after)
        assertEquals(next,Files.readString(file))
        assertTrue(BackportIdentifierPass().analyze(root).changes.isEmpty())
    }

    private fun reject(code: String) {
        val result = analyze(code)
        assertEquals(code,Files.readString(file))
        assertTrue(result.notes.none { it.section == NeoBackportRecipeCallbacks.SECTION },code)
        for (c in result.changes) {
            assertFalse("Objects.requireNonNull(token)" in c.after)
            assertEquals(code.count { it == '@' },c.after.count { it == '@' })
        }
    }

    @Test fun preserveOverloadsUnsupportedRootAndOneRegistryRead() = positive(source)
    @Test fun adaptRolesRatherThanNamesOrPackages() = positive(source.replace("kitchen", "local.sample")
        .replace("Named","Different").replace("Group","Batch").replace("emit(","deliver(")
        .replace("worker","generator").replace(Regex("""\bput\("""),"relay("))
    @Test fun preserveWindowsTrivia() = positive(source.replace("\n","\r\n\t"))
    @Test fun rejectShadowingAndNonNativeRootCallers() {
        val file = src.resolve("Other.java")
        for (name in listOf("Override","UnsupportedOperationException","RecipeOutput","Recipe","ICondition",
                "String","java","net","ResourceLocation","AdvancementHolder")) {
            Files.writeString(file,"package kitchen; class $name {}")
            reject(source)
        }
        for (call in listOf("sink.includeRootAdvancement();","Runnable f = sink::includeRootAdvancement;")) {
            Files.writeString(file,"package elsewhere; class Use { void read(net.minecraft.data.recipes.RecipeOutput sink) { $call } }")
            reject(source)
        }
        Files.writeString(file,"package net.neoforged.neoforge.common.conditions; class ICondition {}")
        reject(source)
    }
    @Test fun rejectProtocolChanges() {
        for ((old,new) in listOf(
            "import net.minecraft.data.recipes.RecipeOutput;" to "import foreign.RecipeOutput;",
            "public final class Named" to "public class Named",
            "public static final class Group" to "public class Group",
            "additional.length == 0" to "additional.length == 1",
            "token.identifier()" to "token.registry()",
            "put(filtered,entry,step)" to "put(destination,entry,step)",
            "put(wrapped,entry,step)" to "put(filtered,entry,step)",
            "put(filtered,entry,step);" to "put(filtered,entry,step); filters.clear();",
            "goal != null && step != null" to "goal != null",
            "new AdvancementHolder(goal" to "new AdvancementHolder(name",
            "Registries.RECIPE" to "Registries.ITEM",
            ", name),entry" to ", goal),entry",
            "return filtered.advancement()" to "return destination.advancement()",
            "worker.accept(redirect)" to "worker.accept(destination)",
            "@Override public void includeRootAdvancement() {throw new UnsupportedOperationException(\"no implicit root\");}" to
                "@Override public void includeRootAdvancement() {destination.includeRootAdvancement();}",
            "private Identifier goal;" to "private Identifier goal; private int java;",
            "put(filtered,entry,step);" to "put(filtered,entry,step); if (ignored == null) return;",
            "ICondition... additional" to "ICondition[] additional",
            "worker.accept(redirect)" to "worker.accept(filtered)",
            "new RecipeOutput() {" to "new RecipeOutput() { int other;",
            "@Override public void accept" to "public void accept",
            "List<Consumer<RecipeOutput>>" to "List<Consumer<Object>>",
            "import java.util.List;" to "import java.util.*;",
            "import java.util.ArrayList;" to "import misc.ArrayList;",
            "public static final class Group {" to "public static final class Group extends Ancestor {",
            "put(wrapped,entry,step);" to "put(wrapped,entry,step); put(wrapped,entry,step);",
            "return filtered.advancement();" to "return null;",
            "import net.neoforged.neoforge.common.conditions.ICondition;" to "import foreign.ICondition;",
            "new UnsupportedOperationException" to "new IllegalArgumentException")) {
            val edited = source.replace(old,new)
            assertNotEquals(source,edited)
            reject(edited)
        }
    }
}
