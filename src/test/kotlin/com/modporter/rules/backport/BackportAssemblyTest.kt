package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportAssemblyTest {
    @TempDir lateinit var root: Path
    private val pass=BackportIdentifierPass()
    private fun write(rel:String,text:String):Path {
        val f=root.resolve("src/main/java").resolve(rel)
        Files.createDirectories(f.parent)
        Files.writeString(f,text)
        return f
    }

    private val direct="""
        package example;
        import net.minecraft.core.HolderLookup;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.CustomRecipe;
        import net.minecraft.world.item.crafting.CraftingBookCategory;
        import net.minecraft.world.item.crafting.CraftingInput;
        import javax.annotation.Nonnull;
        public class Crafted extends CustomRecipe {
            private final CraftingBookCategory value;
            public Crafted(CraftingBookCategory kind) { super(); this.value=kind; }
            @Override public CraftingBookCategory category() { return this.value; }
            @Nonnull
            public ItemStack assemble(@Nonnull CraftingInput from, @Nonnull HolderLookup.Provider regs) {
                return assemble(from);
            }
            @Nonnull
            @Override
            public ItemStack assemble(@Nonnull CraftingInput arg) {
                // assemble(from) remains the only delegation.
                return arg.getItem(0).copy();
            }
        }
    """.trimIndent()

    private val contract="""
        package api;
        import net.minecraft.core.HolderLookup;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.RecipeInput;
        import net.minecraft.world.item.crafting.Recipe;
        public interface Operations<K extends RecipeInput> extends Recipe<K> {
            ItemStack assemble(K source, HolderLookup.Provider lookup);
        }
    """.trimIndent()
    private val parent="""
        package crafting;
        import net.minecraft.world.item.crafting.Recipe;
        import net.neoforged.neoforge.items.wrapper.RecipeWrapper;
        public abstract class Delegate implements Recipe<RecipeWrapper>, api.Operations<RecipeWrapper> {}
    """.trimIndent()
    private val wrapped="""
        package another;
        import crafting.Delegate;
        import net.neoforged.neoforge.items.wrapper.RecipeWrapper;
        import net.minecraft.core.HolderLookup;
        import net.minecraft.core.NonNullList;
        import net.minecraft.world.item.ItemStack;
        public class Cook extends Delegate {
            public ItemStack result;
            public NonNullList<ItemStack> products;
            @Override public ItemStack assemble(RecipeWrapper inv, HolderLookup.Provider lookup) {
                return this.result.copy();
            }
            @Override public ItemStack assemble(RecipeWrapper inventory) {
                return this.result.copy();
            }
        }
    """.trimIndent()

    private fun plan(original:String,expected:String,file:String) {
        val path=write(file,original)
        val analysis=pass.analyze(root)
        assertTrue(analysis.errors.isEmpty(),analysis.errors.toString())
        assertEquals(1,analysis.changes.size)
        assertTrue(analysis.notes.any { it.section == NeoBackportAssembly.SECTION &&
            it.text.contains("both assemble overloads") && it.text.contains("external overrides") })
        assertEquals(original,Files.readString(path))
        val result=pass.apply(root)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertEquals(expected,Files.readString(path))
        val again=pass.apply(root)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty(),again.errors.toString())
    }

    @Test fun preservesBothConcreteSignaturesAndDelegation() {
        for (eol in listOf("\n","\r\n","\r")) {
            val expected=direct.replace("super();","super(kind);")
                .replace("@Nonnull\n    public ItemStack assemble","@Override @Nonnull\n    public ItemStack assemble")
                .replace("    @Override\n    public ItemStack assemble","    public ItemStack assemble")
            plan(direct.replace("\n",eol),expected.replace("\n",eol),"example/Crafted.java")
        }
    }

    @Test fun neverDropsInlineTriviaOrOtherAnnotations() {
        val original=direct.replace("    @Override\n    public ItemStack assemble",
            "    @Override /* native */ public ItemStack assemble")
        val expected=original.replace("super();","super(kind);")
            .replace("@Nonnull\n    public ItemStack assemble","@Override @Nonnull\n    public ItemStack assemble")
            .replace("@Override /* native */","/* native */")
        plan(original,expected,"example/Crafted.java")
    }

    @Test fun adjacentMarkersCannotJoinWithTheNextIdentifier() {
        val original=direct.replace("    @Nonnull\n    @Override\n    public ItemStack assemble",
            "    @Nonnull@Override public ItemStack assemble")
        val expected=original.replace("super();","super(kind);")
            .replace("@Nonnull\n    public ItemStack assemble","@Override @Nonnull\n    public ItemStack assemble")
            .replace("@Nonnull@Override public", "@Nonnull public")
        plan(original,expected,"example/Crafted.java")
    }

    @Test fun keepsAliasingVersusCopyAndListGuardsUnderRenamedInheritance() {
        write("api/Operations.java",contract)
        write("crafting/Delegate.java",parent)
        for (body in listOf(
            "return this.result;",
            "return this.result.copy();",
            "return this.products.get(0).copy();",
            "if (this.products.size() > 0) return this.products.get(0).copy(); return ItemStack.EMPTY;"
        )) {
            val original=wrapped.replace("return this.result.copy();",body)
            val expected=original.replace("@Override public ItemStack assemble(RecipeWrapper inventory)",
                "public ItemStack assemble(RecipeWrapper inventory)")
            plan(original,expected,"another/Cook.java")
        }
    }

    private fun deny(original:String, file:String) {
        val path=write(file,original)
        val result=pass.apply(root)
        assertTrue(result.errors.any{"Recipe assembly" in it},"${result.errors} / $original")
        assertEquals(original,Files.readString(path))
    }

    @Test fun rejectsMismatchedSignaturesBodiesAndShadowedMarkers() {
        for ((old,replacement) in listOf(
            "return assemble(from);" to "return assemble(other);",
            "return assemble(from);" to "notifyChange(); return assemble(from);",
            "return assemble(from);" to "return assemble(from).copy();",
            "return assemble(from);" to "return another.assemble(from);",
            "return arg.getItem(0).copy();" to "return assemble(arg, null);",
            "super();" to "super(kind);",
            "import net.minecraft.core.HolderLookup;" to "import foreign.HolderLookup;",
            "import net.minecraft.world.item.ItemStack;" to "import foreign.ItemStack;",
            "HolderLookup.Provider regs" to "HolderLookup.Provider... regs",
            "import javax.annotation.Nonnull;" to "import foreign.Override; import javax.annotation.Nonnull;",
            "public ItemStack assemble" to "public synchronized ItemStack assemble",
            "public class Crafted" to "public abstract class Crafted",
            "extends CustomRecipe {" to "extends CustomRecipe implements Extra {",
            "private final" to "class Override {} private final"
        )) {
            assertTrue(old in direct)
            deny(direct.replace(old,replacement),"example/Crafted.java")
        }
    }

    @Test fun doesNotAssumeClosedDispatchWithProjectOverridesOrIndirectReferences() {
        for (other in listOf(
            "class Derived extends example.Crafted {}",
            "class Outside { Object r=new example.Crafted(kind) {}; }",
            "class Outside { Object r=recipe::assemble; }",
            "class Outside { Object r=t.getDeclaredMethod(\"assemble\",p); }",
            "@interface Override {}",
            "class Crafted {}"
        )) {
            write("other/Outside.java","package other; $other")
            deny(direct,"example/Crafted.java")
        }
    }

    @Test fun rejectsInProjectDispatchInterceptionAndFrameInspection() {
        for (other in listOf(
            "@Mixin(example.Crafted.class) class Injected {}",
            "@Mixin({External.class, example.Crafted.class}) class Injected {}",
            "@Mixin(targets = \"example.Crafted\") class Injected {}",
            "@Mixin(targets = {\"net/minecraft/world/item/crafting/Recipe\"}) class Injected {}",
            "@Mixin(value = External.class, targets = {\"example.Crafted\"}) class Injected {}",
            "@Mixin(targets = NAME) class Injected {}",
            "class Inspect { Object get() { return example.Crafted.class::getDeclaredMethods; } }",
            "class Inspect { Object get() { return Thread.currentThread()::getStackTrace; } }",
            "class Inspect { Object get() { return StackWalker.getInstance(); } }",
            "class Inspect { Object find() { return example.Crafted.class.getMethod(\"asse\" + \"mble\"); } }"
        )) {
            write("other/Outside.java","package other; $other")
            deny(direct,"example/Crafted.java")
        }
        write("other/Outside.java", """
            package other;
            // getCallerClass and StackWalker mentioned in diagnostics are not calls.
            @Mixin(External.class) class Injected { String unrelated = "getStackTrace"; }
        """.trimIndent())
        deny(direct.replace("return arg.", "Thread.currentThread().getStackTrace(); return arg."), "example/Crafted.java")
        deny(direct.replace("public class Crafted", "@Generate public class Crafted"), "example/Crafted.java")
        write("example/Crafted.java",direct)
        val plan=pass.analyze(root)
        assertTrue(plan.errors.isEmpty() && plan.changes.size==1)
    }

    @Test fun wrapperAncestorsAreAlsoPartOfTheTargetSet() {
        write("api/Operations.java",contract)
        write("crafting/Delegate.java",parent)
        for (other in listOf("crafting.Delegate", "api.Operations", "RecipeWrapper", "Recipe")) {
            write("other/Outside.java","package other; @Mixin($other.class) class Injected {}")
            deny(wrapped,"another/Cook.java")
        }
    }

    @Test fun anUnrelatedThrownErrorMessageIsNotASelector() {
        write("other/Outside.java","""
            package other;
            class Outside {
                void reject(String arg) {
                    throw new IllegalStateException("cannot assemble the item: " + arg);
                }
            }
        """.trimIndent())
        write("example/Crafted.java",direct)
        val result=pass.analyze(root)
        assertTrue(result.errors.isEmpty() && result.changes.size==1,result.errors.toString())
    }

    @Test fun rejectsUnboundOrChangedWrapperInheritance() {
        write("api/Operations.java",contract)
        write("crafting/Delegate.java",parent)
        for ((old,replacement) in listOf(
            "import crafting.Delegate;" to "import foreign.Delegate;",
            "import net.neoforged.neoforge.items.wrapper.RecipeWrapper;" to
                "import net.neoforged.neoforge.items.wrapper.RecipeWrapper; import foreign.*;",
            "return this.result.copy();" to "return this.result;",
            "return this.result.copy();" to "return lookup.produce();",
            "HolderLookup.Provider lookup" to "Object lookup",
            "@Override public ItemStack assemble(RecipeWrapper inv," to "public ItemStack assemble(RecipeWrapper inv,"
        )) {
            assertTrue(old in wrapped)
            deny(wrapped.replaceFirst(old,replacement),"another/Cook.java")
        }
        for (other in listOf(
            parent.replace("Recipe<RecipeWrapper>", "Recipe<Wrong>"),
            parent.replace("api.Operations","other.Operations"),
            parent.replace("class Delegate","class Delegate<T>"),
            parent.replace("{}", "{ public ItemStack assemble(RecipeWrapper inv){return null;} }")
        )) {
            write("crafting/Delegate.java",other)
            deny(wrapped,"another/Cook.java")
        }
        write("crafting/Delegate.java",parent)
        write("api/Operations.java",contract.replace("Recipe<K>","Recipe<Other>"))
        deny(wrapped,"another/Cook.java")
    }

    @Test fun identicalUnknownEffectsAreNotAProof() {
        write("api/Operations.java",contract)
        write("crafting/Delegate.java",parent)
        for (body in listOf("return create();", "return shared;", "return this.result.copyWithCount(1);",
            "recordUse(); return this.result;", "return this.products.get(1).copy();")) {
            deny(wrapped.replace("return this.result.copy();",body),"another/Cook.java")
        }
    }

    @Test fun unrelatedAssembleDoesNotSelectTheRule() {
        val f=write("other/Unrelated.java","""
            package other;
            import net.neoforged.neoforge.items.wrapper.RecipeWrapper;
            import net.minecraft.world.item.ItemStack;
            class Unrelated extends External {
                RecipeWrapper unused;
                @Override public Object assemble(Object x) { return x; }
                public Object assemble(Object x,Object y) { return assemble(x); }
            }
        """.trimIndent())
        val before=Files.readString(f)
        val passResult=pass.apply(root)
        assertTrue(passResult.errors.isEmpty() && passResult.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }
}
