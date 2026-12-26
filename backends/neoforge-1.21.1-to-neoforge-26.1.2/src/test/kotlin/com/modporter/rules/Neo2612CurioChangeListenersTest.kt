// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.rules.neoforge1211to2612.Neo2612CurioChangeListeners
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Neo2612CurioChangeListenersTest {
    @TempDir
    lateinit var temp: Path

    private val baseType = "top.theillusivec4.curios.api.event.CurioChangeEvent"
    private val itemType = "$baseType.Item"
    private val stateType = "$baseType.State"

    @Test
    fun `contract pins the one old coordinate and the two disjoint target events`() {
        val contract = Neo2612CurioChangeListeners.contract
        assertEquals(1, contract.schemaVersion)
        assertEquals("top.theillusivec4.curios:curios-neoforge", contract.module)
        assertEquals(listOf("9.2.3+1.21.1"), contract.sourceVersions)
        assertEquals("top.theillusivec4.curios:curios-neoforge:15.0.0+26.1.2", contract.targetCoordinate)
        assertEquals(baseType, contract.baseEvent)
        assertEquals(listOf(itemType, stateType), contract.concreteEvents)
        assertEquals(
            "bbd3169f3fd05a5319b4519706f4a6f5b21bbc2a643d7a59b650460f39e0d640",
            contract.evidence.sourceHandlerClassSha256
        )
        assertEquals(
            "13f508379101081c526b78d7d24f7abf24204f901fcdb044da40016a38e4f3eb",
            contract.evidence.targetApiEntrySha256
        )
        assertEquals(
            "996469de7dbab8362c4ef59af6bb97fb4f99f80a8cc3d16c3a9dbcb11a896df5",
            contract.evidence.targetCommonEventsClassSha256
        )
        assertEquals(
            "1a45cc7e5f7168f666c384959b592b572472212a6fd57e38c523653e4decf494",
            contract.evidence.targetStacksHandlerClassSha256
        )
        assertTrue(contract.evidence.sources.isNotEmpty())
    }

    @Test
    fun `typed base subscriber retains its ABI and body while two concrete subscribers forward exactly once`() {
        val fixture = fixture("positive")
        val unit = fixture.unit("example.CurioListeners")
        val owner = unit.getClassByName("CurioListeners").orElseThrow()
        val handler = owner.methods.single { it.nameAsString == "onCurioChange" }
        val originalBody = handler.body.orElseThrow()
        val originalParameter = handler.getParameter(0)
        val originalStatements = originalBody.statements.toList()
        val originalAnnotation = handler.annotations.single { it.nameAsString == "SubscribeEvent" }.toString()
        val directCall = owner.methods.single { it.nameAsString == "direct" }
            .findAll(MethodCallExpr::class.java).single { it.nameAsString == "onCurioChange" }
        val classLiteral = owner.findAll(ClassExpr::class.java).single { it.type.toString() == "CurioChangeEvent" }
        val directReference = owner.findAll(MethodReferenceExpr::class.java)
            .single { it.identifier == "onCurioChange" }

        val applied = apply(fixture)

        assertSame(handler, owner.methods.single { it.nameAsString == "onCurioChange" })
        assertSame(originalBody, handler.body.orElseThrow())
        assertSame(originalParameter, handler.getParameter(0))
        originalStatements.forEachIndexed { index, statement ->
            assertSame(statement, handler.body.orElseThrow().getStatement(index))
        }
        assertEquals(baseType, handler.getParameter(0).type.resolve().describe())
        assertTrue(handler.isPublic)
        assertTrue(handler.isStatic)
        assertEquals("void", handler.typeAsString)
        assertFalse(handler.isAnnotationPresent("SubscribeEvent"))
        assertSame(directCall, owner.methods.single { it.nameAsString == "direct" }
            .findAll(MethodCallExpr::class.java).single { it.nameAsString == "onCurioChange" })
        assertSame(classLiteral, owner.findAll(ClassExpr::class.java).single { it.type.toString() == "CurioChangeEvent" })
        assertSame(
            directReference,
            owner.findAll(MethodReferenceExpr::class.java).single { it.identifier == "onCurioChange" }
        )

        val wrappers = concreteWrappers(owner.methods)
        assertEquals(setOf(itemType, stateType), wrappers.keys)
        assertEquals(2, owner.methods.count { it.isAnnotationPresent("SubscribeEvent") })
        wrappers.forEach { (type, wrapper) ->
            assertTrue(wrapper.isPublic, wrapper.toString())
            assertTrue(wrapper.isStatic, wrapper.toString())
            assertEquals("void", wrapper.typeAsString)
            assertEquals(type, wrapper.getParameter(0).type.resolve().describe())
            assertEquals(originalAnnotation, wrapper.annotations.single { it.nameAsString == "SubscribeEvent" }.toString())
            val call = wrapper.body.orElseThrow().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "onCurioChange" }
            assertEquals(1, call.arguments.size)
            val cast = call.arguments.single().asCastExpr()
            assertEquals(baseType, cast.type.resolve().describe())
            assertEquals(wrapper.getParameter(0).nameAsString, cast.expression.asNameExpr().nameAsString)
        }

        val printed = applied.printed.getValue("example/CurioListeners.java")
        assertPrintMatches(unit, printed)
        assertContains(printed, "public static void onCurioChange(CurioChangeEvent event)")
        assertContains(printed, "($baseType)")

        val beforeSecond = LexicalPreservingPrinter.print(unit)
        val second = Neo2612CurioChangeListeners(fixture.root, fixture.units.values.toList(), fixture.modules)
        assertTrue(fixture.units.values.all { second.plan(it).isEmpty() && second.lateActions(it).isEmpty() })
        assertEquals(beforeSecond, LexicalPreservingPrinter.print(unit))
    }

    @Test
    fun `wrapper names avoid exact existing signatures without changing the existing methods`() {
        val seed = fixture("collision-seed")
        apply(seed)
        val seedOwner = seed.unit("example.CurioListeners").getClassByName("CurioListeners").orElseThrow()
        val generated = concreteWrappers(seedOwner.methods).mapValues { it.value.nameAsString }
        val collisions = generated.entries.joinToString("\n") { (type, name) ->
            "public static void $name(CurioChangeEvent.${type.substringAfterLast('.')} event) {}"
        }
        val source = handlerSource(extraMembers = collisions)
        val fixture = fixture("collisions", source)
        val owner = fixture.unit("example.CurioListeners").getClassByName("CurioListeners").orElseThrow()
        val originals = owner.methods.filter { method -> generated.values.any { it == method.nameAsString } }.associateWith { it.clone() }

        apply(fixture)

        originals.forEach { (method, clone) ->
            assertSame(method, owner.methods.single { it === method })
            assertEquals(clone, method)
        }
        val wrappers = concreteWrappers(owner.methods)
        assertEquals(setOf(itemType, stateType), wrappers.keys)
        wrappers.forEach { (type, method) ->
            assertNotEquals(generated.getValue(type), method.nameAsString)
        }
    }

    @Test
    fun `foreign similarly named event is ignored even when Curios coordinates match`() {
        val source = """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            public final class CurioListeners {
                public static final class CurioChangeEvent {}
                @SubscribeEvent
                public static void onCurioChange(CurioChangeEvent event) {}
            }
        """.trimIndent()
        val fixture = fixture("foreign", source)
        val unit = fixture.unit("example.CurioListeners")
        val before = LexicalPreservingPrinter.print(unit)
        val family = Neo2612CurioChangeListeners(fixture.root, fixture.units.values.toList(), fixture.modules)

        assertTrue(fixture.units.values.all { family.plan(it).isEmpty() })
        assertEquals(before, LexicalPreservingPrinter.print(unit))
    }

    @Test
    fun `wrong or absent Curios source coordinates refuse before any source write`() {
        assertRefusal("no-module", handlerSource(), emptyList())
        assertRefusal("wrong-version", handlerSource(), curiosModules("9.0.5+1.21.1"))
        assertRefusal(
            "wrong-module",
            handlerSource(),
            listOf(module("top.theillusivec4.curios", "curios-forge", "9.2.3+1.21.1"))
        )
    }

    @Test
    fun `unsupported handler shapes refuse before any source write`() {
        val standard = handlerSource()
        val variants = linkedMapOf(
            "private" to standard.replace("public static void onCurioChange", "private static void onCurioChange"),
            "instance" to standard.replace("public static void onCurioChange", "public void onCurioChange"),
            "return" to standard.replace("public static void onCurioChange", "public static int onCurioChange")
                .replace("event.getFrom().touch();", "event.getFrom().touch(); return 1;"),
            "extra-parameter" to standard.replace(
                "onCurioChange(CurioChangeEvent event)",
                "onCurioChange(CurioChangeEvent event, Object extra)"
            ),
            "generic" to standard.replace(
                "public static void onCurioChange",
                "public static <T> void onCurioChange"
            ),
            "throws" to standard.replace(
                "onCurioChange(CurioChangeEvent event) {",
                "onCurioChange(CurioChangeEvent event) throws Exception {"
            ),
            "parameter-annotation" to standard.replace(
                "onCurioChange(CurioChangeEvent event)",
                "onCurioChange(@Deprecated CurioChangeEvent event)"
            )
        )
        variants.forEach { (name, source) -> assertRefusal(name, source) }
    }

    @Test
    fun `construction subclassing manual posts and abstract-base registrations refuse before source writes`() {
        val variants = linkedMapOf(
            "construction" to handlerSource(extraMembers = """
                public static CurioChangeEvent construct(
                        net.minecraft.world.entity.LivingEntity entity,
                        net.minecraft.world.item.ItemStack from,
                        net.minecraft.world.item.ItemStack to) {
                    return new CurioChangeEvent(entity, from, to) {};
                }
            """.trimIndent()),
            "constructor-reference" to handlerSource(extraMembers = """
                public interface Factory {
                    CurioChangeEvent make(
                        net.minecraft.world.entity.LivingEntity entity,
                        net.minecraft.world.item.ItemStack from,
                        net.minecraft.world.item.ItemStack to);
                }
                public static final Factory FACTORY = CurioChangeEvent::new;
            """.trimIndent()),
            "custom-subclass" to handlerSource(extraMembers = """
                public static final class CustomChange extends CurioChangeEvent {
                    public CustomChange(
                            net.minecraft.world.entity.LivingEntity entity,
                            net.minecraft.world.item.ItemStack from,
                            net.minecraft.world.item.ItemStack to) {
                        super(entity, from, to);
                    }
                }
            """.trimIndent()),
            "manual-post" to handlerSource(extraMembers = """
                public static void post(CurioChangeEvent event) {
                    ManualBus.post(event);
                }
                private static final class ManualBus {
                    static void post(Object event) {}
                }
            """.trimIndent()),
            "explicit-base-registration" to handlerSource(extraMembers = """
                private static final net.neoforged.bus.api.IEventBus EVENT_BUS = null;
                static {
                    EVENT_BUS.addListener(CurioChangeEvent.class, CurioListeners::onCurioChange);
                }
            """.trimIndent()),
            "inferred-method-reference-registration" to handlerSource(extraMembers = """
                private static final net.neoforged.bus.api.IEventBus EVENT_BUS = null;
                static { EVENT_BUS.addListener(CurioListeners::onCurioChange); }
            """.trimIndent()),
            "typed-lambda-registration" to handlerSource(extraMembers = """
                private static final net.neoforged.bus.api.IEventBus EVENT_BUS = null;
                static {
                    EVENT_BUS.addListener((CurioChangeEvent event) -> onCurioChange(event));
                }
            """.trimIndent()),
            "typed-consumer-registration" to handlerSource(extraMembers = """
                private static final net.neoforged.bus.api.IEventBus EVENT_BUS = null;
                private static final java.util.function.Consumer<CurioChangeEvent> LISTENER =
                    CurioListeners::onCurioChange;
                static { EVENT_BUS.addListener(LISTENER); }
            """.trimIndent())
        )
        variants.forEach { (name, source) -> assertRefusal(name, source) }
    }

    @Test
    fun `transformed source dispatches Item and State once and preserves identity empty null and direct ABI flows`() {
        val fixture = fixture("execution")
        val applied = apply(fixture)
        val sourceRoot = temp.resolve("curio-execution-sources").createDirectories()
        API.forEach { (relative, source) -> put(sourceRoot, relative, source) }
        put(sourceRoot, "example/CurioListeners.java", applied.printed.getValue("example/CurioListeners.java"))
        put(sourceRoot, "example/Probe.java", PROBE_SOURCE)
        put(sourceRoot, "example/CurioExecutionProbe.java", EXECUTION_SOURCE)

        assertEquals(
            "item|state|activation|null-item|null-state|direct|consumer",
            compileAndInvoke(sourceRoot)
        )
    }

    @Test
    fun `anonymous IEventBus register Object instance listener fans out to non-static wrappers while standalone anonymous refuses`() {
        val anonSource = """
            package example;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import top.theillusivec4.curios.api.event.CurioChangeEvent;
            public final class CurioListeners {
                public static void register(IEventBus bus) {
                    bus.register(new Object() {
                        @SubscribeEvent
                        public void onCurioChange(CurioChangeEvent event) {
                            Probe.record(event, event.getEntity(), event.getFrom(), event.getTo());
                        }
                    });
                }
            }
        """.trimIndent()
        val fixture = fixture("anon-bus", anonSource)
        val applied = apply(fixture)
        val printed = applied.printed.getValue("example/CurioListeners.java")
        assertContains(printed, "public void onCurioChange(CurioChangeEvent event)")
        assertContains(printed, "this.onCurioChange((top.theillusivec4.curios.api.event.CurioChangeEvent) event);")
        assertContains(printed, "top.theillusivec4.curios.api.event.CurioChangeEvent.Item")
        assertContains(printed, "top.theillusivec4.curios.api.event.CurioChangeEvent.State")
        assertFalse(printed.contains("public static void onCurioChange\$modporter"), printed)
        assertFalse(printed.contains("java.lang.reflect"), printed)

        val beforeSecond = LexicalPreservingPrinter.print(fixture.unit("example.CurioListeners"))
        val second = Neo2612CurioChangeListeners(fixture.root, fixture.units.values.toList(), fixture.modules)
        assertTrue(fixture.units.values.all { second.plan(it).isEmpty() && second.lateActions(it).isEmpty() })
        assertEquals(beforeSecond, LexicalPreservingPrinter.print(fixture.unit("example.CurioListeners")))

        // Negative: anonymous listener NOT directly passed to IEventBus.register must still fail closed
        val detachedAnon = """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import top.theillusivec4.curios.api.event.CurioChangeEvent;
            public final class CurioListeners {
                public static Object detached() {
                    return new Object() {
                        @SubscribeEvent
                        public void onCurioChange(CurioChangeEvent event) {}
                    };
                }
            }
        """.trimIndent()
        assertRefusal("detached-anon", detachedAnon)

        // Negative: curse.maven:curios-309927 without matching CurioChangeEvent.class SHA-256 fails closed
        assertRefusal(
            "unverified-cursemaven-curios",
            anonSource,
            listOf(module("curse.maven", "curios-309927", "6529130"))
        )
    }

    private fun concreteWrappers(methods: List<MethodDeclaration>): Map<String, MethodDeclaration> = methods
        .filter { it.parameters.size == 1 && it.isAnnotationPresent("SubscribeEvent") }
        .associateBy { it.getParameter(0).type.resolve().describe() }
        .filterKeys { it == itemType || it == stateType }

    private fun apply(fixture: Fixture): Applied {
        val family = Neo2612CurioChangeListeners(fixture.root, fixture.units.values.toList(), fixture.modules)
        fixture.units.values.forEach { unit -> family.plan(unit).forEach { it() } }
        fixture.units.values.forEach { unit -> family.lateActions(unit).forEach { it() } }
        val printed = fixture.units.mapValues { (_, unit) -> LexicalPreservingPrinter.print(unit) }
        printed.forEach { (relative, source) -> assertPrintMatches(fixture.units.getValue(relative), source) }
        return Applied(family, printed)
    }

    private fun assertRefusal(
        name: String,
        source: String,
        modules: List<ResolvedSourceModule> = curiosModules()
    ) {
        val fixture = fixture(name, source, modules)
        val before = fixture.units.mapValues { LexicalPreservingPrinter.print(it.value) }
        assertFailsWith<IllegalArgumentException> {
            val family = Neo2612CurioChangeListeners(fixture.root, fixture.units.values.toList(), fixture.modules)
            fixture.units.values.forEach { unit -> family.plan(unit).forEach { it() } }
            fixture.units.values.forEach { unit -> family.lateActions(unit).forEach { it() } }
        }
        fixture.units.forEach { (relative, unit) ->
            assertEquals(before.getValue(relative), LexicalPreservingPrinter.print(unit), relative)
        }
    }

    private fun fixture(
        name: String,
        source: String = handlerSource(),
        modules: List<ResolvedSourceModule>? = null
    ): Fixture {
        val root = temp.resolve(name).createDirectories()
        val apiRoot = root.resolve("api").createDirectories()
        val sourceRoot = root.resolve("src/main/java").createDirectories()
        put(root, "gradle.properties", "mod_id=example")
        API.forEach { (relative, text) -> put(apiRoot, relative, text) }
        val files = linkedMapOf("example/CurioListeners.java" to put(sourceRoot, "example/CurioListeners.java", source))
        put(sourceRoot, "example/Probe.java", PROBE_SOURCE)
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = files.mapValues { (_, file) -> LexicalPreservingPrinter.setup(parser.parse(file).result.orElseThrow()) }
        return Fixture(root, units, modules ?: curiosModules())
    }

    private fun handlerSource(extraMembers: String = "") = """
        package example;

        import net.neoforged.bus.api.EventPriority;
        import net.neoforged.bus.api.SubscribeEvent;
        import top.theillusivec4.curios.api.event.CurioChangeEvent;

        public final class CurioListeners {
            public static final Class<?> EVENT_TYPE = CurioChangeEvent.class;
            public static final java.util.function.Consumer<CurioChangeEvent> DIRECT_REFERENCE =
                CurioListeners::onCurioChange;

            @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
            public static void onCurioChange(CurioChangeEvent event) {
                Probe.record(event, event.getEntity(), event.getFrom(), event.getTo());
                event.getFrom().touch();
            }

            public static void direct(CurioChangeEvent event) {
                onCurioChange(event);
            }

            $extraMembers
        }
    """.trimIndent()

    private fun curiosModules(version: String = "9.2.3+1.21.1") = listOf(
        module("top.theillusivec4.curios", "curios-neoforge", version)
    )

    private fun module(group: String, name: String, version: String): ResolvedSourceModule {
        val file = temp.resolve("modules").resolve("$name-$version.jar")
        file.parent.createDirectories()
        if (!Files.exists(file)) ZipOutputStream(Files.newOutputStream(file)).use { }
        return ResolvedSourceModule(group, name, version, file, "compileClasspath")
    }

    private fun assertPrintMatches(unit: CompilationUnit, source: String) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val reparsed = parser.parse(source).result.orElseThrow()
        val intended = parser.parse(unit.toString()).result.orElseThrow()
        assertEquals(intended, reparsed, source)
    }

    private fun compileAndInvoke(sourceRoot: Path): String {
        val classes = temp.resolve("curio-execution-classes").createDirectories()
        val sources = Files.walk(sourceRoot).use { paths ->
            paths.filter { it.toString().endsWith(".java") }.sorted().toList()
        }
        val diagnostics = ByteArrayOutputStream()
        val arguments = listOf(
            "--release",
            "17",
            "-proc:none",
            "-encoding",
            "UTF-8",
            "-d",
            classes.toString()
        ) + sources.map(Path::toString)
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(
            0,
            compiler.run(null, diagnostics, diagnostics, *arguments.toTypedArray()),
            diagnostics.toString("UTF-8")
        )
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.CurioExecutionProbe").getMethod("verify").invoke(null) as String
        }
    }

    private fun put(root: Path, relative: String, source: String): Path {
        val file = root.resolve(relative)
        file.parent.createDirectories()
        file.writeText(source.trimIndent() + "\n")
        return file
    }

    private data class Fixture(
        val root: Path,
        val units: Map<String, CompilationUnit>,
        val modules: List<ResolvedSourceModule>
    ) {
        fun unit(name: String): CompilationUnit = units.values.single {
            it.primaryType.flatMap { type -> type.fullyQualifiedName }.orElse(null) == name
        }
    }

    private data class Applied(
        val family: Neo2612CurioChangeListeners,
        val printed: Map<String, String>
    )

    companion object {
        private val API = linkedMapOf(
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public final class LivingEntity {}
            """,
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public final class Item {
                    private final String name;
                    public Item(String name) { this.name = name; }
                    public String name() { return this.name; }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public final class ItemStack {
                    public static final ItemStack EMPTY = new ItemStack(null, 0, "empty");
                    private final Item item;
                    private final int count;
                    private final String components;
                    public ItemStack(Item item, int count, String components) {
                        this.item = item;
                        this.count = count;
                        this.components = components;
                    }
                    public Item item() { return this.item; }
                    public int count() { return this.count; }
                    public String components() { return this.components; }
                    public void touch() {}
                }
            """,
            "net/neoforged/bus/api/EventPriority.java" to """
                package net.neoforged.bus.api;
                public enum EventPriority { HIGHEST, HIGH, NORMAL, LOW, LOWEST }
            """,
            "net/neoforged/bus/api/IEventBus.java" to """
                package net.neoforged.bus.api;
                public interface IEventBus {
                    void register(Object target);
                    <T> void addListener(java.util.function.Consumer<T> listener);
                    <T> void addListener(Class<T> type, java.util.function.Consumer<T> listener);
                }
            """,
            "net/neoforged/bus/api/SubscribeEvent.java" to """
                package net.neoforged.bus.api;
                @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
                @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
                public @interface SubscribeEvent {
                    EventPriority priority() default EventPriority.NORMAL;
                    boolean receiveCanceled() default false;
                }
            """,
            "top/theillusivec4/curios/api/event/CurioChangeEvent.java" to """
                package top.theillusivec4.curios.api.event;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ItemStack;
                public abstract class CurioChangeEvent {
                    private final LivingEntity entity;
                    private final ItemStack from;
                    private final ItemStack to;
                    protected CurioChangeEvent(LivingEntity entity, ItemStack from, ItemStack to) {
                        this.entity = entity;
                        this.from = from;
                        this.to = to;
                    }
                    public LivingEntity getEntity() { return this.entity; }
                    public ItemStack getFrom() { return this.from; }
                    public ItemStack getTo() { return this.to; }
                    public static final class Item extends CurioChangeEvent {
                        public Item(LivingEntity entity, ItemStack from, ItemStack to) {
                            super(entity, from, to);
                        }
                    }
                    public static final class State extends CurioChangeEvent {
                        public State(LivingEntity entity, ItemStack from, ItemStack to) {
                            super(entity, from, to);
                        }
                    }
                }
            """
        )

        private val PROBE_SOURCE = """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import top.theillusivec4.curios.api.event.CurioChangeEvent;
            public final class Probe {
                public static int calls;
                public static CurioChangeEvent event;
                public static LivingEntity entity;
                public static ItemStack from;
                public static ItemStack to;
                public static void reset() {
                    calls = 0;
                    event = null;
                    entity = null;
                    from = null;
                    to = null;
                }
                public static void record(
                        CurioChangeEvent value,
                        LivingEntity living,
                        ItemStack previous,
                        ItemStack current) {
                    calls++;
                    event = value;
                    entity = living;
                    from = previous;
                    to = current;
                }
            }
        """.trimIndent()

        private val EXECUTION_SOURCE = """
            package example;
            import java.lang.reflect.InvocationTargetException;
            import java.lang.reflect.Method;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.bus.api.EventPriority;
            import net.neoforged.bus.api.SubscribeEvent;
            import top.theillusivec4.curios.api.event.CurioChangeEvent;
            public final class CurioExecutionProbe {
                private static void check(boolean condition, String message) {
                    if (!condition) throw new AssertionError(message);
                }
                private static int dispatch(CurioChangeEvent event) throws Exception {
                    int invoked = 0;
                    for (Method method : CurioListeners.class.getDeclaredMethods()) {
                        SubscribeEvent annotation = method.getAnnotation(SubscribeEvent.class);
                        if (annotation == null || method.getParameterCount() != 1 ||
                                !method.getParameterTypes()[0].isInstance(event)) continue;
                        check(annotation.priority() == EventPriority.HIGHEST, "priority");
                        check(annotation.receiveCanceled(), "receiveCanceled");
                        method.setAccessible(true);
                        method.invoke(null, event);
                        invoked++;
                    }
                    return invoked;
                }
                private static void receipt(
                        CurioChangeEvent event,
                        LivingEntity entity,
                        ItemStack from,
                        ItemStack to,
                        String label) {
                    check(Probe.calls == 1, label + " calls");
                    check(Probe.event == event, label + " event");
                    check(Probe.entity == entity, label + " entity");
                    check(Probe.from == from, label + " from");
                    check(Probe.to == to, label + " to");
                }
                private static void malformed(CurioChangeEvent event, String label) throws Exception {
                    Probe.reset();
                    try {
                        dispatch(event);
                        throw new AssertionError(label + " accepted");
                    } catch (InvocationTargetException expected) {
                        check(expected.getCause() instanceof NullPointerException, label + " cause");
                    }
                    receipt(event, event.getEntity(), null, null, label);
                }
                public static String verify() throws Exception {
                    LivingEntity entity = new LivingEntity();
                    Item first = new Item("first");
                    Item second = new Item("second");
                    ItemStack fromItem = new ItemStack(first, 1, "a");
                    ItemStack toItem = new ItemStack(second, 1, "a");
                    CurioChangeEvent.Item item = new CurioChangeEvent.Item(entity, fromItem, toItem);
                    Probe.reset();
                    check(dispatch(item) == 1, "item dispatch count");
                    receipt(item, entity, fromItem, toItem, "item");

                    ItemStack fromState = new ItemStack(first, 1, "a");
                    ItemStack toState = new ItemStack(first, 2, "b");
                    check(fromState.item() == toState.item(), "state item identity");
                    CurioChangeEvent.State state = new CurioChangeEvent.State(entity, fromState, toState);
                    Probe.reset();
                    check(dispatch(state) == 1, "state dispatch count");
                    receipt(state, entity, fromState, toState, "state");

                    CurioChangeEvent.Item activation = new CurioChangeEvent.Item(
                        entity, ItemStack.EMPTY, ItemStack.EMPTY
                    );
                    Probe.reset();
                    check(dispatch(activation) == 1, "activation dispatch count");
                    receipt(activation, entity, ItemStack.EMPTY, ItemStack.EMPTY, "activation");

                    malformed(new CurioChangeEvent.Item(entity, null, null), "null-item");
                    malformed(new CurioChangeEvent.State(entity, null, null), "null-state");

                    Probe.reset();
                    CurioListeners.direct(item);
                    receipt(item, entity, fromItem, toItem, "direct");
                    Probe.reset();
                    CurioListeners.DIRECT_REFERENCE.accept(item);
                    receipt(item, entity, fromItem, toItem, "consumer");
                    check(CurioListeners.EVENT_TYPE == CurioChangeEvent.class, "class literal ABI");
                    return "item|state|activation|null-item|null-state|direct|consumer";
                }
            }
        """.trimIndent()
    }
}
