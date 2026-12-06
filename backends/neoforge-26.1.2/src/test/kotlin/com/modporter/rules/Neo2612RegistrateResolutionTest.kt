// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class Neo2612RegistrateResolutionTest {
    @TempDir lateinit var temp: Path

    private data class Bound(val unit: CompilationUnit, val types: CombinedTypeSolver)

    private fun put(root: Path, path: String, source: String) = root.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent() + "\n")
    }

    private fun bind(name: String, probe: String, extra: Map<String, String> = emptyMap()): Bound {
        val root = temp.resolve(name).createDirectories()
        val sources = registrateApi() + extra + ("probe/Probe.java" to probe)
        sources.forEach { (path, source) -> put(root, path, source) }
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(root, config))
        types.add(ReflectionTypeSolver())
        val unit = JavaParser(config).parse(root.resolve("probe/Probe.java")).result.orElseThrow()
        return Bound(unit, types)
    }

    @Test fun `project functional callback erasure binds DataGenContext getName through generic builder chains`() {
        val bound = bind("registrate", """
            package probe;
            import source.*;
            final class Probe<T extends Block> {
                private final Owner owner = null;
                String getName() { return "entry"; }
                T getEntry() { return null; }
                <I extends Item> ItemBuilder<I, Probe<T>> item(NonNullBiFunction<? super T, Item.Properties, ? extends I> factory) {
                    return owner.<I, Probe<T>>item(this, getName(), p -> factory.apply(getEntry(), p))
                        .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/generated"));
                }
                ItemBuilder<? extends Item, Probe<T>> spawnEgg() {
                    return owner.<Item, Probe<T>>item(this, getName() + "_spawn", Item::new)
                        .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "item/template_spawn_egg"));
                }
            }
        """)
        val calls = bound.unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getName" && it.scope.isPresent }
        assertEquals(2, calls.size)
        for (call in calls) {
            assertEquals(
                "source.DataGenContext.getName()",
                Neo2612Resolution.methodOnErasure(call, bound.types)?.qualifiedSignature
            )
            assertEquals("source.DataGenContext.getName()", Neo2612Resolution.method(call, bound.types).qualifiedSignature)
        }
    }

    @Test fun `Registrate object self type erasure binds TestMod item model context getName`() {
        val bound = bind("registrate-object", """
            package probe;
            import source.*;
            final class Probe {
                private final Registrate registrate = Registrate.create("testmod");
                private final ItemEntry<Item> testitem = registrate.object("testitem")
                    .item(Item::new)
                    .onRegister(item -> {})
                    .properties(properties -> properties)
                    .color(() -> () -> (stack, index) -> 0)
                    .tag("beds")
                    .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/stone"))
                    .register();
            }
        """)
        val call = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
        assertEquals(
            "source.DataGenContext.getName()",
            Neo2612Resolution.methodOnErasure(call, bound.types)?.qualifiedSignature
        )
        assertEquals("source.DataGenContext.getName()", Neo2612Resolution.method(call, bound.types).qualifiedSignature)
    }

    @Test fun `source static method reference result preserves the inherited generic transform chain`() {
        val bound = bind("registrate-transform", """
            package probe;
            import source.*;
            final class Probe {
                static final class TestBlock extends Block {
                    TestBlock(Block.Properties properties) { super(properties); }
                }
                private final Registrate registrate = Registrate.create("testmod");
                private final BlockBuilder<TestBlock, Registrate> testblock = registrate.object("testblock")
                    .block(TestBlock::new)
                    .transform(Probe::applyDiamondDrop)
                    .recipe((ctx, prov) -> {})
                    .tag("bamboo_plantable_on", "dragon_immune")
                    .tag("wither_immune")
                    .color(() -> () -> (state, world, pos, index) -> 0)
                    .item()
                        .color(() -> () -> (stack, index) -> 0)
                        .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/testblock"))
                        .build();

                private static <T extends Block, P> BlockBuilder<T, P> applyDiamondDrop(BlockBuilder<T, P> builder) {
                    return builder;
                }
            }
        """)
        val call = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
        assertEquals(
            "source.DataGenContext.getName()",
            Neo2612Resolution.methodOnErasure(call, bound.types)?.qualifiedSignature
        )
        assertEquals("source.DataGenContext.getName()", Neo2612Resolution.method(call, bound.types).qualifiedSignature)
    }

    @Test fun `nominal builder return remains recoverable with an unrelated untyped method reference`() {
        val bound = bind("registrate-nominal-reference", """
            package probe;
            import source.*;
            final class Probe {
                static final class TestBlock extends Block {
                    TestBlock(Block.Properties properties) { super(properties); }
                }
                private final Registrate registrate = Registrate.create("testmod");
                private final BlockBuilder<TestBlock, Registrate> testblock = registrate.object("testblock")
                    .block(TestBlock::new)
                    .configure(Missing::normalize)
                    .item()
                        .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/testblock"))
                        .build();
            }
        """)
        val call = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
        assertEquals(
            "source.DataGenContext.getName()",
            Neo2612Resolution.methodOnErasure(call, bound.types)?.qualifiedSignature
        )
        assertEquals("source.DataGenContext.getName()", Neo2612Resolution.method(call, bound.types).qualifiedSignature)
    }

    @Test fun `unresolved overloaded or incompatible static references stay outside the return inference fallback`() {
        val cases = listOf(
            Triple("unresolved", "Missing::applyDiamondDrop", ""),
            Triple(
                "overloaded",
                "Probe::applyDiamondDrop",
                """
                    private static <T extends Block, P> BlockBuilder<T, P> applyDiamondDrop(BlockBuilder<T, P> builder) {
                        return builder;
                    }
                    private static <T extends Item, P> ItemBuilder<T, P> applyDiamondDrop(ItemBuilder<T, P> builder) {
                        return builder;
                    }
                """
            ),
            Triple(
                "incompatible",
                "Probe::applyDiamondDrop",
                """
                    private static <T extends Item, P> ItemBuilder<T, P> applyDiamondDrop(ItemBuilder<T, P> builder) {
                        return builder;
                    }
                """
            )
        )
        for ((name, reference, methods) in cases) {
            val bound = bind("refuse-transform-$name", """
                package probe;
                import source.*;
                final class Probe {
                    static final class TestBlock extends Block {
                        TestBlock(Block.Properties properties) { super(properties); }
                    }
                    private final Registrate registrate = Registrate.create("testmod");
                    private final BlockBuilder<TestBlock, Registrate> testblock = registrate.object("testblock")
                        .block(TestBlock::new)
                        .transform($reference)
                        .item()
                            .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/testblock"))
                            .build();
                    $methods
                }
            """)
            val call = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
            assertNull(Neo2612Resolution.methodOnErasure(call, bound.types), name)
            if (name == "overloaded") {
                // BlockBuilder and ItemBuilder inputs are disjoint: the full resolver can select the former.
                // The deliberately narrower source-reference fallback still refuses multiple declarations.
                assertEquals("source.DataGenContext.getName()", call.resolve().qualifiedSignature)
                assertEquals("source.DataGenContext.getName()", Neo2612Resolution.method(call, bound.types).qualifiedSignature)
            } else {
                assertFailsWith<RuntimeException>(name) { Neo2612Resolution.method(call, bound.types) }
            }
        }
    }

    @Test fun `unsupported type variable bounds do not authorize a callback member owner`() {
        val cases = listOf(
            Triple(
                "method-inferred",
                """
                    package probe;
                    import source.*;
                    final class Probe {
                        private final MethodFactory factory = null;
                        private final Object entry = factory.object("testitem")
                            .item(Missing.FACTORY)
                            .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/stone"))
                            .register();
                    }
                """,
                mapOf(
                    "source/MethodFactory.java" to """
                        package source;
                        public final class MethodFactory {
                            public <S extends AbstractRegistrate<S>> S object(String name) { return null; }
                        }
                    """
                )
            ),
            Triple(
                "object-only",
                """
                    package probe;
                    import source.*;
                    final class Probe<S extends Object> {
                        private final ObjectFactory<S> factory = null;
                        private final Object entry = factory.object("testitem")
                            .item(Missing.FACTORY)
                            .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/stone"))
                            .register();
                    }
                """,
                mapOf(
                    "source/ObjectFactory.java" to """
                        package source;
                        public final class ObjectFactory<S extends Object> {
                            public S object(String name) { return null; }
                        }
                    """
                )
            ),
            Triple(
                "unbounded",
                """
                    package probe;
                    import source.*;
                    final class Probe<S> {
                        private final UnboundedFactory<S> factory = null;
                        private final Object entry = factory.object("testitem")
                            .item(Missing.FACTORY)
                            .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/stone"))
                            .register();
                    }
                """,
                mapOf(
                    "source/UnboundedFactory.java" to """
                        package source;
                        public final class UnboundedFactory<S> {
                            public S object(String name) { return null; }
                        }
                    """
                )
            ),
            Triple(
                "intersection",
                """
                    package probe;
                    import source.*;
                    final class Probe<S extends AbstractRegistrate<S> & Marker> {
                        private final IntersectionFactory<S> factory = null;
                        private final Object entry = factory.object("testitem")
                            .item(Missing.FACTORY)
                            .model((ctx, prov) -> prov.withExistingParent(ctx.getName(), "block/stone"))
                            .register();
                    }
                """,
                mapOf(
                    "source/Marker.java" to "package source; public interface Marker {}",
                    "source/IntersectionFactory.java" to """
                        package source;
                        public final class IntersectionFactory<S extends AbstractRegistrate<S> & Marker> {
                            public S object(String name) { return null; }
                        }
                    """
                )
            )
        )
        for ((name, probe, extra) in cases) {
            val bound = bind("refuse-$name", probe, extra)
            val call = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
            assertNull(Neo2612Resolution.methodOnErasure(call, bound.types), name)
            assertFailsWith<RuntimeException>(name) { Neo2612Resolution.method(call, bound.types) }
            assertEquals("ctx.getName()", call.toString(), name)
        }
    }

    @Test fun `differing project and native callback erasures do not authorize a member owner`() {
        val bound = bind(
            "ambiguous",
            """
                package probe;
                import source.*;
                final class Probe {
                    void configure(Ambiguous builder) {
                        builder.model((ctx) -> ctx.getName(), Missing.VALUE);
                    }
                }
            """,
            mapOf(
                "source/NativeContext.java" to "package source; public final class NativeContext { public String getName() { return null; } }",
                "source/ProjectCallback.java" to "package source; public interface ProjectCallback { void accept(DataGenContext<Item, Item> ctx); }",
                "source/NativeCallback.java" to "package source; public interface NativeCallback { void accept(NativeContext ctx); }",
                "source/Ambiguous.java" to """
                    package source;
                    public final class Ambiguous {
                        public void model(ProjectCallback callback, Object marker) {}
                        public void model(NativeCallback callback, String marker) {}
                    }
                """
            )
        )
        val call = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
        assertNull(Neo2612Resolution.methodOnErasure(call, bound.types))
        assertFailsWith<RuntimeException> { Neo2612Resolution.method(call, bound.types) }
    }
    private fun registrateApi() = mapOf(
        "source/Block.java" to """
            package source;
            public class Block {
                public Block(Properties properties) {}
                public static final class Properties {}
            }
        """,
        "source/Item.java" to """
            package source;
            public class Item {
                public Item(Properties properties) {}
                public static final class Properties {}
            }
        """,
        "source/NonNullBiFunction.java" to """
            package source;
            @FunctionalInterface
            public interface NonNullBiFunction<T, U, R> extends java.util.function.BiFunction<T, U, R> {}
        """,
        "source/NonNullBiConsumer.java" to """
            package source;
            @FunctionalInterface
            public interface NonNullBiConsumer<T, U> extends java.util.function.BiConsumer<T, U> {}
        """,
        "source/NonNullFunction.java" to """
            package source;
            @FunctionalInterface
            public interface NonNullFunction<T, R> extends java.util.function.Function<T, R> {}
        """,
        "source/Builder.java" to """
            package source;
            public interface Builder<R, T extends R, P, S extends Builder<R, T, P, S>> {
                @SuppressWarnings("unchecked")
                default <R2, T2 extends R2, P2, S2 extends Builder<R2, T2, P2, S2>>
                S2 transform(NonNullFunction<S, S2> function) {
                    return function.apply((S) this);
                }
            }
        """,
        "source/AbstractBuilder.java" to """
            package source;
            public abstract class AbstractBuilder<R, T extends R, P, S extends Builder<R, T, P, S>>
                implements Builder<R, T, P, S> {}
        """,
        "source/DataGenContext.java" to """
            package source;
            public final class DataGenContext<R, E extends R> {
                public String getName() { return null; }
                public E getEntry() { return null; }
            }
        """,
        "source/ModelProvider.java" to """
            package source;
            public final class ModelProvider {
                public void withExistingParent(String name, String parent) {}
            }
        """,
        "source/ItemColor.java" to """
            package source;
            @FunctionalInterface
            public interface ItemColor { int color(Object stack, int index); }
        """,
        "source/ItemEntry.java" to """
            package source;
            public final class ItemEntry<T extends Item> {}
        """,
        "source/ItemBuilder.java" to """
            package source;
            public final class ItemBuilder<T extends Item, P> extends AbstractBuilder<Item, T, P, ItemBuilder<T, P>> {
                public ItemBuilder<T, P> onRegister(java.util.function.Consumer<? super T> callback) { return this; }
                public ItemBuilder<T, P> properties(java.util.function.UnaryOperator<Item.Properties> callback) { return this; }
                public ItemBuilder<T, P> color(java.util.function.Supplier<java.util.function.Supplier<ItemColor>> callback) { return this; }
                public ItemBuilder<T, P> tag(String tag) { return this; }
                public ItemBuilder<T, P> model(NonNullBiConsumer<DataGenContext<Item, T>, ModelProvider> callback) {
                    return this;
                }
                public ItemEntry<T> register() { return null; }
                public P build() { return null; }
            }
        """,
        "source/BlockColor.java" to """
            package source;
            @FunctionalInterface
            public interface BlockColor { int color(Object state, Object world, Object pos, int index); }
        """,
        "source/RecipeProvider.java" to "package source; public final class RecipeProvider {}",
        "source/BlockBuilder.java" to """
            package source;
            public final class BlockBuilder<T extends Block, P> extends AbstractBuilder<Block, T, P, BlockBuilder<T, P>> {
                public BlockBuilder<T, P> recipe(NonNullBiConsumer<DataGenContext<Block, T>, RecipeProvider> callback) {
                    return this;
                }
                public BlockBuilder<T, P> tag(String... tags) { return this; }
                public BlockBuilder<T, P> configure(NonNullFunction<String, String> callback) { return this; }
                public BlockBuilder<T, P> color(java.util.function.Supplier<java.util.function.Supplier<BlockColor>> callback) {
                    return this;
                }
                public ItemBuilder<Item, BlockBuilder<T, P>> item() { return null; }
            }
        """,
        "source/AbstractRegistrate.java" to """
            package source;
            public abstract class AbstractRegistrate<S extends AbstractRegistrate<S>> {
                @SuppressWarnings("unchecked")
                protected final S self() { return (S) this; }
                public S object(String name) { return self(); }
                public <T extends Item> ItemBuilder<T, S> item(java.util.function.Function<Item.Properties, T> factory) {
                    return null;
                }
                public <T extends Block> BlockBuilder<T, S> block(java.util.function.Function<Block.Properties, T> factory) {
                    return null;
                }
            }
        """,
        "source/Registrate.java" to """
            package source;
            public final class Registrate extends AbstractRegistrate<Registrate> {
                public static Registrate create(String modid) { return new Registrate(); }
            }
        """,
        "source/Owner.java" to """
            package source;
            public final class Owner {
                public <I extends Item, P> ItemBuilder<I, P> item(
                    P parent, String name, java.util.function.Function<Item.Properties, ? extends I> factory
                ) { return null; }
            }
        """
    )
}
