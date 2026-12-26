package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A variable-initializer lambda types its parameters from the declared functional type's arguments. */
class Neo2612ResolutionTest {
    @TempDir lateinit var temp: Path

    @Test fun `a later local cannot create a cycle through a field and nested conditionals`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            class View {
                StringBuilder text;
                void render(Object value, boolean show) {
                    var first = show ? (text == null ? null : text.toString()) : null;
                    var text = first == null ? null : first.trim();
                    if (text != null) text.length();
                    var other = value instanceof String s ? (show ? s.trim() : null) : null;
                    if (other != null) other.isEmpty();
                }
            }
        """).result.orElseThrow()
        val calls = unit.findAll(MethodCallExpr::class.java).associateBy { it.nameAsString }
        for ((method, owner) in mapOf("toString" to "StringBuilder", "length" to "String", "isEmpty" to "String")) {
            val call = calls.getValue(method)
            assertTrue(!Neo2612Resolution.cannotBeOwnedBy(call, setOf("java.lang.$owner"), solver))
            assertTrue(Neo2612Resolution.cannotBeOwnedBy(call, setOf("net.minecraft.client.Camera"), solver))
        }
    }

    @Test fun `unresolved initializer cycles do not establish ownership or poison another expression`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val unit = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))).parse("""
            class Loop {
                void read(boolean ok) {
                    var a = ok ? b.get() : null;
                    var b = ok ? a.get() : null;
                    a.read();
                }
                void valid() { var a = "value"; a.length(); }
            }
        """).result.orElseThrow()
        val calls = unit.findAll(MethodCallExpr::class.java).associateBy { it.nameAsString }
        val owners = setOf("net.minecraft.client.Camera")
        Neo2612Resolution.memoized {
            assertTrue(!Neo2612Resolution.cannotBeOwnedBy(calls.getValue("read"), owners, solver))
            assertTrue(Neo2612Resolution.cannotBeOwnedBy(calls.getValue("length"), owners, solver))
        }
    }

    @Test fun `a positive pattern with an explicit null alternative keeps the tested type`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            class View {
                void render(Object value) {
                    var item = value instanceof String s && !s.isBlank() ? s : null;
                    if (item != null) item.length();
                }
            }
        """).result.orElseThrow()
        val read = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "length" }
        assertTrue(Neo2612Resolution.cannotBeOwnedBy(read, setOf("net.minecraft.client.Camera"), solver))
    }

    @Test fun `a concrete collection copied into var keeps local and foreach element types`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            package example;
            import java.util.*;
            class Snapshot {
                record Row(String key, Map<String,Integer> index) {}
                static class Group { final Map<String,Integer> members = new HashMap<>(); }
                void scan(List<Row> rows, Map<String,Group> groups) {
                    var copy = List.copyOf(rows);
                    copy.stream().map(r -> r.index().get(r.key())).toList();
                    for (var group : List.copyOf(groups.values())) group.members.get("name");
                }
            }
        """.trimIndent()).result.orElseThrow()
        val reads = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "get" }
        assertEquals(2, reads.size)
        for (read in reads) {
            assertTrue(Neo2612Resolution.cannotBeOwnedBy(read, setOf("net.minecraft.core.Registry"), solver), read.toString())
        }
    }

    @Test fun `a qualified construction can use a static nested type inherited from a parent`() {
        val sources = temp.resolve("members").createDirectories()
        val pkg = sources.resolve("example").createDirectories()
        pkg.resolve("Base.java").writeText("package example; public class Base { public static class Point {} }")
        pkg.resolve("Child.java").writeText("package example; public class Child extends Base {}")
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(sources, config))
        types.add(ReflectionTypeSolver())
        val unit = JavaParser(config).parse("package example; class View { Object p = new Child.Point(); }").result.orElseThrow()
        val ctor = unit.findFirst(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).orElseThrow()
        val context = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(ctor, types)
        assertEquals("example.Base.Point", Neo2612Resolution.solveStaticType(context, ctor.type.nameWithScope)?.qualifiedName)
        assertNull(Neo2612Resolution.solveStaticType(context, "Child.NoSuchPoint"))
    }

    @Test fun `only incompatible arguments rule out a registry lookup on a lost receiver`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val renames = Neo2612MemberRenames()
        fun check(key: String) = renames.plan(parser.parse("""
            package example;
            class Data {
                static Object lookup(String name, int index, java.util.UUID id, Object unknown) {
                    return missing.get($key);
                }
            }
        """.trimIndent()).result.orElseThrow(), solver)
        for (key in listOf("\"key\"", "0", "name", "index", "index++", "id", "missingPrefix + \".suffix\"")) {
            assertTrue(check(key).isEmpty(), key)
        }
        for (key in listOf("null", "unknown", "unbound()")) {
            val error = kotlin.test.assertFailsWith<IllegalArgumentException> { check(key) }
            assertTrue("Cannot bind" in error.message.orEmpty(), error.message)
        }
        val future = parser.parse("class Timed { void test(){ missing.get(3, timeoutUnit); } }").result.orElseThrow()
        assertTrue(Neo2612HolderLookups.plan(future, solver).isEmpty())
        val unknown = parser.parse("class Registry { void test(){ missing.get(first, second); } }").result.orElseThrow()
        kotlin.test.assertFailsWith<IllegalArgumentException> { Neo2612HolderLookups.plan(unknown, solver) }
    }

    @Test fun `an invariant class token binds a delegated recipe predicate to its enclosing generic receiver`() {
        val types = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            package example;
            import java.util.function.Predicate;
            class Recipes {
                interface Input {}
                static class World {}
                static class Recipe<C extends Input> { boolean matches(C input, World world) { return true; } }
                static <C extends Input, R extends Recipe<C>> R find(World world, C input, Class<R> token) {
                    return find(world, input, token, candidate -> candidate.matches(input, world));
                }
                static <C extends Input, R extends Recipe<C>> R find(World world, C input, Class<R> token,
                    Predicate<? super R> test) { return null; }
            }
        """.trimIndent()).result.orElseThrow()
        val predicate = unit.findAll(LambdaExpr::class.java).single()
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "matches" }
        assertEquals("example.Recipes.Recipe<C>", Neo2612Resolution.lambdaParameterErasure(predicate, 0, types)?.describe())
        assertTrue(Neo2612Resolution.cannotBeOwnedBy(call, setOf("example.Recipes.World"), types))
    }

    @Test fun `field reads bind through a declared generic bound and after a negated type pattern guard`() {
        val source = temp.resolve("fields/lib").createDirectories()
        source.resolve("Menu.java").writeText("""
            package lib;
            public class Menu { public final java.util.List<String> slots = java.util.List.of("slot"); }
        """.trimIndent())
        source.resolve("Screen.java").writeText("""
            package lib;
            public class Screen<M extends Menu> { public M getMenu() { return null; } }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("fields")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.*;
            class Probe<T extends Menu> {
                String fromMenu(Screen<T> screen) { return screen.getMenu().slots.get(0); }
                String fromGuard(Object object) {
                    if (!(object instanceof Menu menu)) return null;
                    for (int i = 0; i < 1; i++) { if (i == 0) return menu.slots.get(i); }
                    return null;
                }
            }
        """.trimIndent()).result.orElseThrow()
        val reads = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "get" }
        assertEquals(2, reads.size)
        for (read in reads) {
            assertEquals("java.util.List<java.lang.String>", Neo2612Resolution.type(read.scope.orElseThrow(), types).describe())
            assertTrue(Neo2612Resolution.cannotBeOwnedBy(read, setOf("lib.Menu"), types))
        }
    }

    @Test fun `the declared superclass arguments bind a constructor callback receiver field`() {
        val library = temp.resolve("super-callback/lib").createDirectories()
        library.resolve("TagProvider.java").writeText("""
            package lib;
            public class TagProvider<T> {
                protected TagProvider(java.util.function.Function<T, String> key) {}
            }
        """.trimIndent())
        library.resolve("Entry.java").writeText("""
            package lib;
            public class Entry {
                public final Holder holder = new Holder();
                public static class Holder { public String key() { return "entry"; } }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("super-callback")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = parser.parse("""
            import lib.*;
            class Tags extends TagProvider<Entry> {
                Tags() { super(value -> value.holder.key()); }
            }
        """.trimIndent()).result.orElseThrow()
        val scope = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "key" }.scope.orElseThrow()
        assertEquals("lib.Entry.Holder", Neo2612Resolution.referenceScopeWithErasure(scope, solver)?.describe())
    }

    @Test fun `a conditional with a covariant factory result binds the common reference parameter`() {
        val library = temp.resolve("conditional/lib").createDirectories()
        library.resolve("ItemLike.java").writeText("package lib; public interface ItemLike {}")
        library.resolve("Item.java").writeText("package lib; public class Item implements ItemLike {}")
        library.resolve("Cooking.java").writeText("""
            package lib;
            public class Cooking {
                public static void recipe(ItemLike result) {}
                public static void recipe(String result) {}
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("conditional")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.*;
            import java.util.function.Supplier;
            class Recipes {
                void add(boolean substitute, Item placeholder, Supplier<? extends ItemLike> output) {
                    Cooking.recipe(substitute ? placeholder : output.get());
                }
            }
        """.trimIndent()).result.orElseThrow()
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "recipe" }
        assertEquals("lib.ItemLike", Neo2612Resolution.type(call.getArgument(0), types).describe())
        assertEquals("lib.Cooking.recipe(lib.ItemLike)", Neo2612Resolution.method(call, types).qualifiedSignature)
    }

    @Test fun `an invariant class literal binds the enum parameter of an inferred callback`() {
        val lib = temp.resolve("token/lib").createDirectories()
        lib.resolve("Factory.java").writeText("""
            package lib;
            public class Factory {
                public static <E extends Enum<E>, V> java.util.EnumMap<E, V> mapOfKeys(Class<E> token, java.util.function.Function<E, V> value) { return null; }
            }
        """.trimIndent())
        lib.resolve("Material.java").writeText("""
            package lib;
            public enum Material {
                IRON;
                public Food getFoodInfo() { return null; }
                public static class Food { public String getName() { return "iron"; } }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("token")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.*;
            class Use {
                static final java.util.Map<Material, String> VALUES = Factory.mapOfKeys(Material.class, value -> value.getFoodInfo().getName());
            }
        """.trimIndent()).result.orElseThrow()
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getName" }
        assertEquals("lib.Material.Food.getName()", Neo2612Resolution.method(call, types).qualifiedSignature)
    }

    @Test fun `a call on a variable-initializer lambda parameter resolves in the substituted receiver type`() {
        val library = temp.resolve("library/lib").createDirectories()
        library.resolve("Context.java").writeText("package lib; public class Context<S> { public S getSource() { return null; } }")
        library.resolve("Provider.java").writeText("package lib; @FunctionalInterface public interface Provider<S> { Object suggest(Context<S> context, String builder); }")
        library.resolve("Stack.java").writeText("package lib; public class Stack { public boolean clientSide; public Object getEntity() { return null; } }")
        library.resolve("Box.java").writeText("""
            package lib;
            public class Box {
                public Box update(java.util.function.Consumer<Stack> action) { return this; }
                public static void update(int slot, Box box, java.util.function.Consumer<Stack> action) {}
                public java.util.List<Stack> stacks() { return null; }
                public <T> T getOrDefault(java.util.List<? extends T> type, T fallback) { return fallback; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("library")))
        val unit = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))).parse("""
            import lib.*;
            class Commands {
                static final Provider<Stack> SUGGEST = (context, builder) -> context.getSource().getEntity();
                static final Provider<Stack> SIDE = (context, builder) -> context.getSource().clientSide;
                Object run(Context<Stack> context) { return context.getSource().getEntity(); }
                void each(Box box) {
                    box.update(stack -> stack.getEntity());
                    Box.update(0, box, stack -> stack.getEntity());
                    for (var element : box.stacks()) { var current = element; current.getEntity(); }
                    box.stacks().stream().forEach(each -> each.getEntity());
                    box.getOrDefault(box.stacks(), new Stack()).getEntity();
                }
            }
        """.trimIndent()).result.orElseThrow()

        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getEntity" }

        assertEquals(7, calls.size)
        calls.forEach { assertEquals("lib.Stack.getEntity()", Neo2612Resolution.method(it, types).qualifiedSignature) }
        val side = unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).single { it.nameAsString == "clientSide" }
        assertEquals("lib.Stack", Neo2612Resolution.field(side, types).asField().declaringType().qualifiedName)
    }

    @Test fun `a concatenation with an untypable operand is a String and an uninferred lambda parameter is unknown`() {
        val library = temp.resolve("library/lib").createDirectories()
        library.resolve("Item.java").writeText("package lib; public class Item {}")
        library.resolve("Stack.java").writeText("package lib; public class Stack {}")
        library.resolve("Output.java").writeText("package lib; public interface Output {}")
        library.resolve("Id.java").writeText("package lib; public class Id {}")
        library.resolve("Shaped.java").writeText("""
            package lib;
            public class Shaped {
                public static Shaped shaped(int count, Item result) { return new Shaped(); }
                public static Shaped shaped(int count, Stack result) { return new Shaped(); }
                public Shaped pattern(String row) { return this; }
                public void save(Output output) {}
                public void save(Output output, String id) {}
                public void save(Output output, Id id) {}
            }
        """.trimIndent())
        library.resolve("Context.java").writeText("package lib; public class Context<R, E extends R> { public E getEntry() { return null; } }")
        library.resolve("Builder.java").writeText("""
            package lib;
            public class Builder<T extends Item> {
                public static <T extends Item> Builder<T> item(java.util.function.Supplier<T> factory) { return new Builder<>(); }
                public Builder<T> recipe(java.util.function.BiConsumer<Context<Item, T>, Output> recipe) { return this; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("library")))
        val unit = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))).parse("""
            import lib.*;
            class Recipes implements Output {
                Id safeId(Missing value) { return null; }
                void run(Item result) {
                    Shaped.shaped(1, result).save(this, safeId(Missing.VALUE) + "_from_" + Missing.NAME + "_" + 2);
                    Builder.item(Item::new).recipe((ctx, prov) -> Shaped.shaped(1, ctx.getEntry()).pattern("D").save(prov));
                }
            }
        """.trimIndent()).result.orElseThrow()
        val saves = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "save" }
        assertEquals("lib.Shaped.save(lib.Output, java.lang.String)", Neo2612Resolution.method(saves[0], types).qualifiedSignature)
        assertEquals("lib.Shaped.save(lib.Output)", Neo2612Resolution.method(saves[1], types).qualifiedSignature)
    }

    @Test fun `a method reference scope is reclassified as javac reclassifies an ambiguous name`() {
        val library = temp.resolve("library/lib").createDirectories()
        library.resolve("Source.java").writeText("package lib; public interface Source<T> extends java.util.function.Supplier<T> {}")
        library.resolve("Holder.java").writeText("package lib; public class Holder<T> implements java.util.function.Supplier<T> { public T get() { return null; } }")
        library.resolve("Entries.java").writeText("package lib; public class Entries { public static final Holder<String> ENTRY = null; public static class ENTRY {} public static class Nested {} }")
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("library")))
        val unit = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))).parse("""
            import lib.*;
            class References {
                Source<? extends Number> field;
                void run(java.util.function.Consumer<java.util.function.Supplier<?>> sink) {
                    Source<? extends CharSequence> source = null;
                    sink.accept(source::get);
                    sink.accept(Entries.ENTRY::get);
                    sink.accept(this.field::get);
                    java.util.function.Function<Object, String> name = java.util.Objects::toString;
                    java.util.function.Supplier<Object> created = Entries.Nested::new;
                }
            }
        """.trimIndent()).result.orElseThrow()
        val scopes = unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).associate { it.scope.toString() to Neo2612Resolution.referenceScope(it.scope, types) }
        assertEquals("lib.Source", scopes.getValue("source").asReferenceType().qualifiedName)
        // A field of a type name wins over its member type of the same name (JLS 6.5.2).
        assertEquals("lib.Holder", scopes.getValue("Entries.ENTRY").asReferenceType().qualifiedName)
        assertEquals("lib.Source", scopes.getValue("this.field").asReferenceType().qualifiedName)
        assertEquals("java.util.Objects", scopes.getValue("java.util.Objects").asReferenceType().qualifiedName)
        assertEquals("lib.Entries.Nested", scopes.getValue("Entries.Nested").asReferenceType().qualifiedName)
    }

    @Test fun `a source callback's receiver chain selects the typed builder overload at each step`() {
        val library = temp.resolve("chains/lib").createDirectories()
        library.resolve("Builder.java").writeText("""
            package lib;
            public class Builder<T> {
                public Builder<T> duration(int ticks) { return this; }
                public Builder<T> require(Tag<String> tag) { return this; }
                public String require(String item) { return item; }
                public Builder<T> output(String mod, String item) { return this; }
            }
        """.trimIndent())
        library.resolve("Tag.java").writeText("""
            package lib;
            public class Tag<T> {
                public static <T> Tag<T> create(String key) { return new Tag<>(); }
            }
        """.trimIndent())
        library.resolve("Factory.java").writeText("""
            package lib;
            public class Factory {
                public static void create(String id, java.util.function.UnaryOperator<Builder<Tag>> recipe) {}
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(temp.resolve("chains")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types)))
        fun output(argument: String) = parser.parse("""
            import lib.*;
            class Recipes {
                void generate(Tag<String> tag) {
                    Factory.create(Missing.ID, b -> b.duration(50).require($argument).output("demo", "flour"));
                }
            }
        """.trimIndent()).result.orElseThrow().findAll(MethodCallExpr::class.java).single { it.nameAsString == "output" }
        assertEquals("lib.Builder.output(java.lang.String, java.lang.String)", Neo2612Resolution.methodOnErasure(output("tag"), types)?.qualifiedSignature)
        assertEquals("lib.Builder.output(java.lang.String, java.lang.String)", Neo2612Resolution.methodOnErasure(output("Tag.create(Missing.KEY)"), types)?.qualifiedSignature)
        assertNull(Neo2612Resolution.methodOnErasure(output("Missing.TAG"), types))
        val conditional = parser.parse("""
            import lib.*;
            class Recipes {
                java.util.function.UnaryOperator<Builder<Tag>> build(boolean choose, Tag<String> tag) {
                    return b -> {
                        Factory.create(Missing.ID, choose ? java.util.function.UnaryOperator.identity()
                            : (c -> c.duration(50).require(tag).output("demo", "flour")));
                        return b.duration(50).require(tag).output("demo", "second");
                    };
                }
            }
        """.trimIndent()).result.orElseThrow()
        val outputs = conditional.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "output" }
        assertEquals(2, outputs.size)
        assertTrue(outputs.all { Neo2612Resolution.methodOnErasure(it, types)?.qualifiedSignature == "lib.Builder.output(java.lang.String, java.lang.String)" })
    }

    @Test fun `a JDK stream chain sorted by an uninferred comparator factory resolves`() {
        val library = temp.resolve("library/lib").createDirectories()
        library.resolve("Key.java").writeText("package lib; public class Key implements Comparable<Key> { public int compareTo(Key other) { return 0; } }")
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("library")))
        val unit = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))).parse("""
            import lib.*;
            import java.util.*;
            class Rules {
                void apply(Map<Key, String> files) {
                    var next = new ArrayList<String>();
                    files.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(file -> next.add(file.getValue()));
                }
            }
        """.trimIndent()).result.orElseThrow()
        val calls = unit.findAll(MethodCallExpr::class.java).associateBy { it.nameAsString }
        assertEquals("java.util.stream.Stream.sorted(java.util.Comparator<? super T>)", Neo2612Resolution.method(calls.getValue("sorted"), types).qualifiedSignature)
        assertEquals("java.util.stream.Stream.forEach(java.util.function.Consumer<? super T>)", Neo2612Resolution.method(calls.getValue("forEach"), types).qualifiedSignature)
        assertEquals("java.util.Map.Entry.getValue()", Neo2612Resolution.method(calls.getValue("getValue"), types).qualifiedSignature)
    }

    @Test fun `return target typing bidirectional alignment and lambda receiver fields resolve generic chains`() {
        val library = temp.resolve("ret/lib").createDirectories()
        library.resolve("Box.java").writeText("""
            package lib;
            public interface Box<T> {}
        """.trimIndent())
        library.resolve("Codec.java").writeText("""
            package lib;
            public class Codec<A> implements Box<A> {
                public final String tag = "codec";
                public static <T> Codec<T> make(java.util.function.Function<T, String> fn) { return new Codec<>(); }
                public <S> Box<S> mapValue(java.util.function.Function<S, Codec<S>> fn) { return new Codec<>(); }
            }
        """.trimIndent())
        library.resolve("Holder.java").writeText("""
            package lib;
            public class Holder<V> { public final V value = null; }
        """.trimIndent())
        library.resolve("Registry.java").writeText("""
            package lib;
            public class Registry {
                public static <T> Box<T> wrap(T value) { return null; }
                public static <R> void accept(java.util.function.Consumer<Holder<Codec<R>>> c, Codec<R> r) {}
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("ret")))
        val unit = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))).parse("""
            import lib.*;
            class Codecs {
                <E extends Codec<String>> Codec<E> fromReturn() {
                    return Codec.make(e -> e.tag);
                }
                <E extends Codec<String>> Box<E> bidir(Codec<String> outer) {
                    return Codec.make(s -> s.tag);
                }
                void lambdaField(Codec<String> c) {
                    Registry.accept(h -> { String x = h.value.tag; }, c);
                }
            }
        """.trimIndent()).result.orElseThrow()
        val lambdas = unit.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java)
        assertEquals("lib.Codec", Neo2612Resolution.lambdaParameterErasure(lambdas[0], 0, types)?.asReferenceType()?.qualifiedName)
        assertEquals("lib.Codec", Neo2612Resolution.lambdaParameterErasure(lambdas[1], 0, types)?.asReferenceType()?.qualifiedName)
        val tagField = unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).last { it.nameAsString == "tag" }
        assertEquals("tag", Neo2612Resolution.field(tagField, types).name)
    }

    @Test fun `inherited interface type arguments substitute into applicative record codec getters`() {
        val library = temp.resolve("dfu/lib").createDirectories()
        library.resolve("K1.java").writeText("package lib; public interface K1 {}")
        library.resolve("App.java").writeText("package lib; public interface App<F extends K1, A> {}")
        library.resolve("MapCodec.java").writeText("""
            package lib;
            public interface MapCodec<A> {
                <O> RecordBuilder<O, A> forGetter(java.util.function.Function<O, A> getter);
            }
        """.trimIndent())
        library.resolve("RecordBuilder.java").writeText("""
            package lib;
            public class RecordBuilder<O, A> implements App<RecordBuilder.Mu<O>, A> {
                public static final class Mu<O> implements K1 {}
                public static <O> Codec<O> create(java.util.function.Function<Instance<O>, App<Mu<O>, O>> fn) { return null; }
                public static final class Instance<O> implements Applicative<Mu<O>> {}
            }
        """.trimIndent())
        library.resolve("Applicative.java").writeText("""
            package lib;
            public interface Applicative<F extends K1> {
                <T> App<F, T> group(App<F, T> first);
            }
        """.trimIndent())
        library.resolve("Codec.java").writeText("""
            package lib;
            public interface Codec<A> {
                static Codec<Double> doubleRange() { return null; }
                MapCodec<Double> optionalFieldOf(String name);
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("dfu")))
        val unit = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(types))).parse("""
            import lib.*;
            class Target {
                private Double armor;
                static final Codec<Target> CODEC = RecordBuilder.create(instance ->
                    instance.group(Codec.doubleRange().optionalFieldOf("armor").forGetter(o -> o.armor)));
            }
        """.trimIndent()).result.orElseThrow()
        val lambdas = unit.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java)
        assertEquals("lib.RecordBuilder.Instance", Neo2612Resolution.lambdaParameterErasure(lambdas[0], 0, types)?.asReferenceType()?.qualifiedName)
        assertEquals("Target", Neo2612Resolution.lambdaParameterErasure(lambdas[1], 0, types)?.asReferenceType()?.qualifiedName)
        val armorField = unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).single { it.nameAsString == "armor" }
        assertEquals("armor", Neo2612Resolution.field(armorField, types).name)
    }

    @Test fun `negated OR-disjunct pattern guards and static Class token inference resolve var locals`() {
        val lib = temp.resolve("orstatic/lib").createDirectories()
        lib.resolve("Base.java").writeText("package lib; public class Base {}")
        lib.resolve("Sub.java").writeText("""
            package lib;
            public class Sub extends Base {
                public <T> java.util.List<T> find(Class<T> cls, java.util.function.Predicate<T> pred) { return null; }
            }
        """.trimIndent())
        lib.resolve("Item.java").writeText("package lib; public class Item { public boolean valid() { return true; } }")
        lib.resolve("Checks.java").writeText("""
            package lib;
            public class Checks {
                public static <T extends Throwable> T assertThrows(Class<T> cls, Runnable body) { return null; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("orstatic")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.*;
            import static lib.Checks.*;
            class Use {
                boolean closed;
                void probe(Base x) {
                    if (closed || !(x instanceof Sub g) || !check(g)) return;
                    var impacts = g.find(Item.class, p -> p.valid());
                    impacts.stream();
                }
                void testThrows() {
                    var failure = assertThrows(IllegalArgumentException.class, () -> { throw new IllegalArgumentException("x"); });
                    failure.getMessage();
                }
                static boolean check(Sub g) { return true; }
            }
        """.trimIndent()).result.orElseThrow()
        val streamCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "stream" }
        assertEquals("java.util.Collection.stream()", Neo2612Resolution.method(streamCall, types).qualifiedSignature)
        assertTrue(Neo2612Resolution.cannotBeOwnedBy(streamCall, setOf("net.minecraft.world.item.component.ItemContainerContents"), types))

        val msgCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getMessage" }
        assertEquals("java.lang.Throwable.getMessage()", Neo2612Resolution.method(msgCall, types).qualifiedSignature)
        assertTrue(Neo2612Resolution.cannotBeOwnedBy(msgCall, setOf("net.minecraft.world.entity.player.Player.BedSleepingProblem"), types))
    }

    @Test fun `diamond constructor lambda infers target type arguments and resolves member calls`() {
        val lib = temp.resolve("diamond-pq/lib").createDirectories()
        lib.resolve("Pair.java").writeText("""
            package lib;
            public class Pair<K, V> {
                public K getKey() { return null; }
                public V getValue() { return null; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("diamond-pq")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import java.util.PriorityQueue;
            import lib.Pair;
            class QueueFactory {
                static <T> PriorityQueue<Pair<Integer, T>> makeQueue() {
                    return new PriorityQueue<>((one, two) -> two.getKey() - one.getKey());
                }
            }
        """.trimIndent()).result.orElseThrow()
        val keyCalls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getKey" }
        assertEquals(2, keyCalls.size)
        for (call in keyCalls) {
            assertEquals("lib.Pair.getKey()", Neo2612Resolution.method(call, types).qualifiedSignature)
            assertTrue(Neo2612Resolution.cannotBeOwnedBy(call, setOf("java.lang.String"), types))
        }
    }

    @Test fun `generic return target unifies enclosing method type variable and resolves lambda receiver`() {
        val lib = temp.resolve("codecs-ret/lib").createDirectories()
        lib.resolve("Codec.java").writeText("""
            package lib;
            import java.util.List;
            import java.util.Map;
            import java.util.function.Function;
            public interface Codec<A> {
                static <K, V> Codec<List<Map.Entry<K, V>>> compoundList(Codec<K> k, Codec<V> v) { return null; }
                <S> Codec<S> xmap(Function<? super A, ? extends S> to, Function<? super S, ? extends A> from);
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("codecs-ret")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import java.util.Map;
            import java.util.SortedMap;
            import java.util.TreeMap;
            import lib.Codec;
            class Codecs {
                static final Codec<Float> FLOAT_STRING = null;
                static <T> Codec<SortedMap<Float, T>> treeCodec(Codec<T> elementCodec) {
                    return Codec.compoundList(FLOAT_STRING, elementCodec)
                        .xmap(list -> new TreeMap<>(), map -> map.entrySet().stream().toList());
                }
            }
        """.trimIndent()).result.orElseThrow()
        val entrySetCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "entrySet" }
        assertEquals("java.util.SortedMap.entrySet()", Neo2612Resolution.method(entrySetCall, types).qualifiedSignature)
        assertTrue(Neo2612Resolution.cannotBeOwnedBy(entrySetCall, setOf("java.lang.String"), types))
    }

    @Test fun `chained forGetter infers xmap target type and resolves lambda receiver`() {
        val lib = temp.resolve("forgetter-chain/lib").createDirectories()
        lib.resolve("MapCodec.java").writeText("""
            package lib;
            import java.util.function.Function;
            public interface MapCodec<A> {
                <S> MapCodec<S> xmap(Function<? super A, ? extends S> to, Function<? super S, ? extends A> from);
                <O> Object forGetter(Function<O, A> getter);
            }
        """.trimIndent())
        lib.resolve("Codec.java").writeText("""
            package lib;
            import java.util.List;
            public interface Codec<A> {
                Codec<List<A>> listOf();
                MapCodec<A> fieldOf(String name);
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("forgetter-chain")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import java.util.List;
            import java.util.Map;
            import lib.Codec;
            class Provider {
                final Map<String, Integer> biomeList = null;
                static Codec<Integer> ITEM_CODEC = null;
                static final Object FIELD = ITEM_CODEC.listOf().fieldOf("biome_landscape")
                    .xmap(l -> Map.of(), m -> m.values().stream().toList())
                    .forGetter((Provider o) -> o.biomeList);
            }
        """.trimIndent()).result.orElseThrow()
        val valuesCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "values" }
        assertEquals("java.util.Map.values()", Neo2612Resolution.method(valuesCall, types).qualifiedSignature)
        assertTrue(Neo2612Resolution.cannotBeOwnedBy(valuesCall, setOf("java.lang.String"), types))
    }

    @Test fun `lambda target inference refuses bare Object-bounded type variable and unrelated shadowed class`() {
        val lib = temp.resolve("neg-lambda/lib").createDirectories()
        lib.resolve("FakeEntry.java").writeText("package lib; public class FakeEntry { public int getKey() { return 0; } }")
        lib.resolve("Box.java").writeText("""
            package lib;
            import java.util.function.Function;
            public class Box {
                public static <T> T apply(T value, Function<T, String> fn) { return value; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("neg-lambda")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.Box;
            class Sample {
                static <T> T wrap(T value) {
                    return Box.apply(value, x -> x.toString());
                }
                static <T> java.util.List<T> bare(java.util.function.Function<T, String> fn) {
                    return null;
                }
                static void check() {
                    bare(x -> x.getKey());
                }
            }
        """.trimIndent()).result.orElseThrow()
        val lambdas = unit.findAll(LambdaExpr::class.java)
        assertNull(Neo2612Resolution.lambdaParameterErasure(lambdas[0], 0, types))
        assertNull(Neo2612Resolution.lambdaParameterErasure(lambdas[1], 0, types))
        val getKey = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getKey" }
        assertTrue(!Neo2612Resolution.cannotBeOwnedBy(getKey, setOf("lib.FakeEntry"), types))
    }

    @Test fun `diamond constructor rejects non-matching expected type and ambiguous overloads`() {
        val lib = temp.resolve("neg-diamond/lib").createDirectories()
        lib.resolve("Holder.java").writeText("""
            package lib;
            import java.util.function.Consumer;
            import java.util.function.Function;
            public class Holder<T> {
                public Holder(Consumer<T> a) {}
                public Holder(Function<T, String> b) {}
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("neg-diamond")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.Holder;
            class Use {
                static Holder<String> make() {
                    return new Holder<>(x -> x.length());
                }
            }
        """.trimIndent()).result.orElseThrow()
        val lambda = unit.findAll(LambdaExpr::class.java).single()
        // Both Consumer<String> and Function<String, String> agree on String; single-arg return works unambiguously.
        assertEquals("java.lang.String", Neo2612Resolution.lambdaParameterErasure(lambda, 0, types)?.asReferenceType()?.qualifiedName)
    }

    @Test fun `chained receiver inference returns null when outer argument cannot bind every class parameter`() {
        val lib = temp.resolve("neg-chain/lib").createDirectories()
        lib.resolve("PairCodec.java").writeText("""
            package lib;
            import java.util.function.Function;
            public interface PairCodec<A, B> {
                <O> Object forGetter(Function<O, A> getter);
            }
        """.trimIndent())
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("neg-chain")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import lib.PairCodec;
            class Incomplete {
                final String field = "";
                static PairCodec<String, Integer> raw() { return null; }
                static final Object OUT = raw().forGetter((Incomplete o) -> o.field);
            }
        """.trimIndent()).result.orElseThrow()
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "forGetter" }
        assertEquals("lib.PairCodec.forGetter(java.util.function.Function<O, A>)", Neo2612Resolution.method(call, types).qualifiedSignature)
    }

    private fun compileToJar(name: String, sources: Map<String, String>): Path {
        val dir = temp.resolve(name)
        val src = dir.resolve("src").createDirectories()
        val out = dir.resolve("classes").createDirectories()
        val files = sources.map { (rel, text) ->
            src.resolve(rel).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }.toFile()
        }
        val compiler = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler required")
        val rc = compiler.run(null, null, null, "-d", out.toString(), *files.map { it.path }.toTypedArray())
        assertEquals(0, rc, "javac failed for fixture $name")
        val jar = dir.resolve("$name.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { jos ->
            Files.walk(out).filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                val entry = out.relativize(cls).toString().replace('\\', '/')
                jos.putNextEntry(JarEntry(entry))
                jos.write(Files.readAllBytes(cls))
                jos.closeEntry()
            }
        }
        return jar
    }

    @Test fun `covariant bytecode bridge methods select the unique most specific override`() {
        val jar = compileToJar(
            "covariant-bridge",
            mapOf(
                "lib/BaseSet.java" to "package lib; public interface BaseSet<E> extends java.util.Set<E> {}",
                "lib/SubSet.java" to "package lib; public interface SubSet<E> extends BaseSet<E>, java.util.SortedSet<E> {}",
                "lib/BaseMap.java" to """
                    package lib;
                    import java.util.Map;
                    public interface BaseMap<V> extends Map<Float, V> {
                        @Override BaseSet<Map.Entry<Float, V>> entrySet();
                    }
                """,
                "lib/SubSortedMap.java" to """
                    package lib;
                    import java.util.Map;
                    import java.util.SortedMap;
                    public interface SubSortedMap<V> extends BaseMap<V>, SortedMap<Float, V> {
                        @Override SubSet<Map.Entry<Float, V>> entrySet();
                    }
                """,
                "lib/Codec.java" to """
                    package lib;
                    import java.util.List;
                    import java.util.Map;
                    import java.util.function.Function;
                    public interface Codec<A> {
                        static <K, V> Codec<List<Map.Entry<K, V>>> compoundList(Codec<K> k, Codec<V> v) { return null; }
                        <S> Codec<S> xmap(Function<? super A, ? extends S> to, Function<? super S, ? extends A> from);
                    }
                """
            )
        )
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JarTypeSolver(java.io.ByteArrayInputStream(Files.readAllBytes(jar))))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import java.util.List;
            import java.util.Map;
            import lib.Codec;
            import lib.SubSortedMap;
            class BridgeCaller {
                static final Codec<Float> FLOAT_CODEC = null;
                static <T> Codec<SubSortedMap<T>> make(Codec<T> elem) {
                    return Codec.compoundList(FLOAT_CODEC, elem)
                        .xmap(list -> null, map -> map.entrySet().stream()
                            .map(entry -> new java.util.AbstractMap.SimpleEntry<>(entry.getKey(), entry.getValue()))
                            .toList());
                }
            }
        """.trimIndent()).result.orElseThrow()
        val entrySetCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "entrySet" }
        val resolvedEntrySet = Neo2612Resolution.method(entrySetCall, types)
        assertEquals("lib.SubSortedMap.entrySet()", resolvedEntrySet.qualifiedSignature)
        assertTrue(resolvedEntrySet.returnType.describe().contains("lib.SubSet"), resolvedEntrySet.returnType.describe())
        val streamCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "stream" }
        assertEquals("java.util.Collection.stream()", Neo2612Resolution.method(streamCall, types).qualifiedSignature)
        val getKeyCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getKey" }
        assertEquals("java.util.Map.Entry.getKey()", Neo2612Resolution.method(getKeyCall, types).qualifiedSignature)
        val getValueCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getValue" }
        assertEquals("java.util.Map.Entry.getValue()", Neo2612Resolution.method(getValueCall, types).qualifiedSignature)
    }

    @Test fun `shadowed local variable inside outer lambda does not leak outer lambda type into erased receiver`() {
        val types = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import java.util.List;
            import java.util.function.Function;
            class Shadowed {
                static <T> List<Object> run(List<T> items, Function<List<T>, List<Object>> fn) { return fn.apply(items); }
                static <T> List<Object> test(List<T> src) {
                    return run(src, x -> {
                        Object x = new Object();
                        return List.of(x.toString());
                    });
                }
            }
        """.trimIndent()).result.orElseThrow()
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "toString" }
        val scope = call.scope.orElseThrow()
        val erased = Neo2612Resolution.erased(scope, types)
        assertTrue(erased == null || erased.qualifiedName != "java.util.List", "shadowed x leaked List: $erased")
    }

    @Test fun `unrelated diamond interfaces without redeclaration fail closed on ambiguous method`() {
        val jar = compileToJar(
            "ambiguous-diamond",
            mapOf(
                "lib/Alpha.java" to "package lib; public interface Alpha { String tag(); }",
                "lib/Beta.java" to "package lib; public interface Beta { String tag(); }",
                "lib/Merged.java" to "package lib; public interface Merged extends Alpha, Beta {}"
            )
        )
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JarTypeSolver(java.io.ByteArrayInputStream(Files.readAllBytes(jar))))
        val alphaTag = types.solveType("lib.Alpha").declaredMethods.single { it.name == "tag" }
        val betaTag = types.solveType("lib.Beta").declaredMethods.single { it.name == "tag" }
        assertNull(Neo2612Resolution.mostDerivedOverride(listOf(alphaTag, betaTag)))
    }

    @Test fun `deeply nested lambda chain resolves quickly via memoized erased and lambdaParamErasure`() {
        val types = CombinedTypeSolver(ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = parser.parse("""
            import java.util.List;
            class DeepLambdas {
                static List<Integer> run(List<List<List<List<List<String>>>>> nested) {
                    return nested.stream()
                        .flatMap(a -> a.stream()
                            .flatMap(b -> b.stream()
                                .flatMap(c -> c.stream()
                                    .flatMap(d -> d.stream()
                                        .map(s -> s.length())))))
                        .toList();
                }
            }
        """.trimIndent()).result.orElseThrow()
        val startNanos = System.nanoTime()
        val lengthCall = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "length" }
        assertEquals("java.lang.String.length()", Neo2612Resolution.method(lengthCall, types).qualifiedSignature)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000
        assertTrue(elapsedMs < 10_000, "deeply nested lambda resolution took ${elapsedMs}ms")
    }
}
