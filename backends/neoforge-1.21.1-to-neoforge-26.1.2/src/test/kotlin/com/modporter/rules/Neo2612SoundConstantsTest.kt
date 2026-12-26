package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612SoundConstantsTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val project: Path,
        val api: Path,
        val files: List<Path>,
        val units: List<CompilationUnit>,
        val solver: TypeSolver,
        val parser: JavaParser
    )

    private data class Reads(val qualified: Array<Any>, val imported: Any, val wildcard: Array<Any>) {
        fun legacyValues(): List<Any> = listOf(qualified[0], wildcard[0], qualified[2], qualified[3], qualified[4], qualified[5], qualified[6])
    }

    private fun put(root: Path, name: String, source: String): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun oldApi(api: Path, holderEat: Boolean = false) {
        put(api, "net/minecraft/sounds/SoundEvent.java", """
            package net.minecraft.sounds;
            public final class SoundEvent {
                private final String id;
                public SoundEvent(String id) { this.id = id; }
                public String id() { return id; }
            }
        """)
        put(api, "net/minecraft/core/Holder.java", """
            package net.minecraft.core;
            public interface Holder<T> {
                T value();
                final class Reference<T> implements Holder<T> {
                    private final T value;
                    public Reference(T value) { this.value = value; }
                    public T value() { return value; }
                }
            }
        """)
        val genericEat = if (holderEat) {
            "public static final net.minecraft.core.Holder.Reference<SoundEvent> GENERIC_EAT = new net.minecraft.core.Holder.Reference<>(new SoundEvent(\"minecraft:entity.generic.eat\"));"
        } else {
            "public static final SoundEvent GENERIC_EAT = new SoundEvent(\"minecraft:entity.generic.eat\");"
        }
        put(api, "net/minecraft/sounds/SoundEvents.java", """
            package net.minecraft.sounds;
            public class SoundEvents {
                public static final SoundEvent CAT_AMBIENT = new SoundEvent("minecraft:entity.cat.ambient");
                public static final SoundEvent WOLF_AMBIENT = new SoundEvent("minecraft:entity.wolf.ambient");
                public static final SoundEvent CHICKEN_AMBIENT = new SoundEvent("minecraft:entity.chicken.ambient");
                public static final SoundEvent CHICKEN_HURT = new SoundEvent("minecraft:entity.chicken.hurt");
                public static final SoundEvent CHICKEN_DEATH = new SoundEvent("minecraft:entity.chicken.death");
                $genericEat
                public static final SoundEvent ITEM_BREAK = new SoundEvent("minecraft:entity.item.break");
            }
        """)
    }

    private fun targetApi(api: Path) {
        put(api, "net/minecraft/resources/Identifier.java", """
            package net.minecraft.resources;
            import java.util.Objects;
            public final class Identifier {
                private final String value;
                private Identifier(String value) { this.value = value; }
                public static Identifier parse(String value) { return new Identifier(value); }
                public static Identifier withDefaultNamespace(String path) { return new Identifier("minecraft:" + path); }
                @Override public boolean equals(Object other) { return other instanceof Identifier id && value.equals(id.value); }
                @Override public int hashCode() { return Objects.hash(value); }
                @Override public String toString() { return value; }
            }
        """)
        put(api, "net/minecraft/core/Holder.java", """
            package net.minecraft.core;
            public interface Holder<T> {
                T value();
                final class Reference<T> implements Holder<T> {
                    private final T value;
                    public Reference(T value) { this.value = value; }
                    public T value() { return value; }
                }
            }
        """)
        put(api, "net/minecraft/core/Registry.java", """
            package net.minecraft.core;
            import java.util.HashMap;
            import java.util.IdentityHashMap;
            import java.util.Map;
            import java.util.Optional;
            import net.minecraft.resources.Identifier;
            public interface Registry<T> {
                T getValue(Identifier id);
                Optional<Holder.Reference<T>> get(Identifier id);
                Identifier getKey(T value);
                static <T> Registry<T> newRegistryForTest() { return new SimpleRegistry<>(); }
                static <T> Holder.Reference<T> registerForHolder(Registry<T> registry, Identifier id, T value) {
                    return ((SimpleRegistry<T>) registry).register(id, value);
                }
                static <T> void replaceForTest(Registry<T> registry, Identifier id, T value) {
                    ((SimpleRegistry<T>) registry).replace(id, value);
                }
                static <T> void removeForTest(Registry<T> registry, Identifier id) {
                    ((SimpleRegistry<T>) registry).remove(id);
                }
                static int sizeForTest(Registry<?> registry) { return ((SimpleRegistry<?>) registry).size(); }
            }
            final class SimpleRegistry<T> implements Registry<T> {
                private final Map<Identifier, Holder.Reference<T>> byKey = new HashMap<>();
                private final Map<T, Identifier> byValue = new IdentityHashMap<>();
                Holder.Reference<T> register(Identifier id, T value) {
                    if (byKey.containsKey(id) || byValue.containsKey(value)) throw new IllegalStateException("duplicate registry value " + id);
                    Holder.Reference<T> holder = new Holder.Reference<>(value);
                    byKey.put(id, holder);
                    byValue.put(value, id);
                    return holder;
                }
                void replace(Identifier id, T value) {
                    Holder.Reference<T> previous = byKey.remove(id);
                    if (previous != null) byValue.remove(previous.value());
                    register(id, value);
                }
                void remove(Identifier id) {
                    Holder.Reference<T> previous = byKey.remove(id);
                    if (previous != null) byValue.remove(previous.value());
                }
                public T getValue(Identifier id) { Holder.Reference<T> holder = byKey.get(id); return holder == null ? null : holder.value(); }
                public Optional<Holder.Reference<T>> get(Identifier id) { return Optional.ofNullable(byKey.get(id)); }
                public Identifier getKey(T value) { return byValue.get(value); }
                int size() { return byKey.size(); }
            }
        """)
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.Identifier;
            import net.minecraft.sounds.SoundEvent;
            public final class BuiltInRegistries {
                public static final Registry<Registry<?>> REGISTRY = Registry.newRegistryForTest();
                public static final Registry<SoundEvent> SOUND_EVENT = Registry.newRegistryForTest();
                static {
                    Registry.registerForHolder(REGISTRY, Identifier.withDefaultNamespace("sound_event"), SOUND_EVENT);
                }
                public static void replaceSoundRegistryObjectForTest() {
                    Registry<SoundEvent> replacement = Registry.newRegistryForTest();
                    Registry.replaceForTest(REGISTRY, Identifier.withDefaultNamespace("sound_event"), replacement);
                }
                private BuiltInRegistries() {}
            }
        """)
        put(api, "net/minecraft/sounds/SoundEvent.java", """
            package net.minecraft.sounds;
            public final class SoundEvent {
                private final String id;
                public SoundEvent(String id) { this.id = id; }
                public String id() { return id; }
            }
        """)
        put(api, "net/minecraft/world/entity/animal/feline/CatSoundVariants.java", """
            package net.minecraft.world.entity.animal.feline;
            public final class CatSoundVariants { public enum SoundSet { CLASSIC, OTHER } }
        """)
        put(api, "net/minecraft/world/entity/animal/feline/CatSoundVariant.java", """
            package net.minecraft.world.entity.animal.feline;
            import net.minecraft.core.Holder;
            import net.minecraft.sounds.SoundEvent;
            public record CatSoundVariant(CatSoundSet adultSounds, CatSoundSet babySounds) {
                public record CatSoundSet(Holder<SoundEvent> ambientSound) {}
            }
        """)
        put(api, "net/minecraft/world/entity/animal/wolf/WolfSoundVariants.java", """
            package net.minecraft.world.entity.animal.wolf;
            public final class WolfSoundVariants { public enum SoundSet { CLASSIC, OTHER } }
        """)
        put(api, "net/minecraft/world/entity/animal/wolf/WolfSoundVariant.java", """
            package net.minecraft.world.entity.animal.wolf;
            import net.minecraft.core.Holder;
            import net.minecraft.sounds.SoundEvent;
            public record WolfSoundVariant(WolfSoundSet adultSounds, WolfSoundSet babySounds) {
                public record WolfSoundSet(Holder<SoundEvent> ambientSound) {}
            }
        """)
        put(api, "net/minecraft/world/entity/animal/chicken/ChickenSoundVariants.java", """
            package net.minecraft.world.entity.animal.chicken;
            public final class ChickenSoundVariants { public enum SoundSet { CLASSIC, OTHER } }
        """)
        put(api, "net/minecraft/world/entity/animal/chicken/ChickenSoundVariant.java", """
            package net.minecraft.world.entity.animal.chicken;
            import net.minecraft.core.Holder;
            import net.minecraft.sounds.SoundEvent;
            public record ChickenSoundVariant(ChickenSoundSet adultSounds, ChickenSoundSet babySounds) {
                public record ChickenSoundSet(Holder<SoundEvent> ambientSound, Holder<SoundEvent> hurtSound, Holder<SoundEvent> deathSound) {}
            }
        """)
        put(api, "net/minecraft/sounds/SoundEvents.java", """
            package net.minecraft.sounds;
            import java.util.HashMap;
            import java.util.Map;
            import net.minecraft.core.Holder;
            import net.minecraft.core.Registry;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.entity.animal.chicken.ChickenSoundVariant;
            import net.minecraft.world.entity.animal.chicken.ChickenSoundVariants;
            import net.minecraft.world.entity.animal.feline.CatSoundVariant;
            import net.minecraft.world.entity.animal.feline.CatSoundVariants;
            import net.minecraft.world.entity.animal.wolf.WolfSoundVariant;
            import net.minecraft.world.entity.animal.wolf.WolfSoundVariants;
            public class SoundEvents {
                public static final Map<CatSoundVariants.SoundSet, CatSoundVariant> CAT_SOUNDS = new HashMap<>();
                public static final Map<WolfSoundVariants.SoundSet, WolfSoundVariant> WOLF_SOUNDS = new HashMap<>();
                public static final Map<ChickenSoundVariants.SoundSet, ChickenSoundVariant> CHICKEN_SOUNDS = new HashMap<>();
                public static final Holder.Reference<SoundEvent> GENERIC_EAT = ref("minecraft:entity.generic.eat");
                public static final Holder.Reference<SoundEvent> ITEM_BREAK = ref("minecraft:entity.item.break");
                static {
                    CAT_SOUNDS.put(CatSoundVariants.SoundSet.CLASSIC, catRegistered("minecraft:entity.cat.ambient", "minecraft:entity.baby_cat.ambient"));
                    WOLF_SOUNDS.put(WolfSoundVariants.SoundSet.CLASSIC, wolfRegistered("minecraft:entity.wolf.ambient", "minecraft:entity.baby_wolf.ambient"));
                    CHICKEN_SOUNDS.put(ChickenSoundVariants.SoundSet.CLASSIC, chickenRegistered("minecraft:entity.chicken", "minecraft:entity.baby_chicken"));
                }
                private static Holder.Reference<SoundEvent> ref(String id) {
                    return Registry.registerForHolder(BuiltInRegistries.SOUND_EVENT, Identifier.parse(id), new SoundEvent(id));
                }
                private static Holder.Reference<SoundEvent> direct(String id) { return new Holder.Reference<>(new SoundEvent(id)); }
                private static CatSoundVariant catRegistered(String adult, String baby) {
                    return new CatSoundVariant(new CatSoundVariant.CatSoundSet(ref(adult)), new CatSoundVariant.CatSoundSet(ref(baby)));
                }
                private static CatSoundVariant catDirect(String adult, String baby) {
                    return new CatSoundVariant(new CatSoundVariant.CatSoundSet(direct(adult)), new CatSoundVariant.CatSoundSet(direct(baby)));
                }
                private static WolfSoundVariant wolfRegistered(String adult, String baby) {
                    return new WolfSoundVariant(new WolfSoundVariant.WolfSoundSet(ref(adult)), new WolfSoundVariant.WolfSoundSet(ref(baby)));
                }
                private static WolfSoundVariant wolfDirect(String adult, String baby) {
                    return new WolfSoundVariant(new WolfSoundVariant.WolfSoundSet(direct(adult)), new WolfSoundVariant.WolfSoundSet(direct(baby)));
                }
                private static ChickenSoundVariant chickenRegistered(String adult, String baby) {
                    return new ChickenSoundVariant(
                        new ChickenSoundVariant.ChickenSoundSet(ref(adult + ".ambient"), ref(adult + ".hurt"), ref(adult + ".death")),
                        new ChickenSoundVariant.ChickenSoundSet(ref(baby + ".ambient"), ref(baby + ".hurt"), ref(baby + ".death"))
                    );
                }
                private static ChickenSoundVariant chickenDirect(String adult, String baby) {
                    return new ChickenSoundVariant(
                        new ChickenSoundVariant.ChickenSoundSet(direct(adult + ".ambient"), direct(adult + ".hurt"), direct(adult + ".death")),
                        new ChickenSoundVariant.ChickenSoundSet(direct(baby + ".ambient"), direct(baby + ".hurt"), direct(baby + ".death"))
                    );
                }
                public static Object[] expected() {
                    return new Object[] {
                        CAT_SOUNDS.get(CatSoundVariants.SoundSet.CLASSIC).adultSounds().ambientSound().value(),
                        WOLF_SOUNDS.get(WolfSoundVariants.SoundSet.CLASSIC).adultSounds().ambientSound().value(),
                        CHICKEN_SOUNDS.get(ChickenSoundVariants.SoundSet.CLASSIC).adultSounds().ambientSound().value(),
                        CHICKEN_SOUNDS.get(ChickenSoundVariants.SoundSet.CLASSIC).adultSounds().hurtSound().value(),
                        CHICKEN_SOUNDS.get(ChickenSoundVariants.SoundSet.CLASSIC).adultSounds().deathSound().value(),
                        GENERIC_EAT.value(),
                        ITEM_BREAK.value()
                    };
                }
                public static int registrySize() { return Registry.sizeForTest(BuiltInRegistries.SOUND_EVENT); }
                public static int rootRegistrySize() { return Registry.sizeForTest(BuiltInRegistries.REGISTRY); }
                public static void replaceClassicWrongIds() {
                    CAT_SOUNDS.put(CatSoundVariants.SoundSet.CLASSIC, catRegistered("minecraft:replacement.cat.ambient", "minecraft:replacement.baby_cat.ambient"));
                    WOLF_SOUNDS.put(WolfSoundVariants.SoundSet.CLASSIC, wolfRegistered("minecraft:replacement.wolf.ambient", "minecraft:replacement.baby_wolf.ambient"));
                    CHICKEN_SOUNDS.put(ChickenSoundVariants.SoundSet.CLASSIC, chickenRegistered("minecraft:replacement.chicken", "minecraft:replacement.baby_chicken"));
                }
                public static void replaceClassicSameIds() {
                    CAT_SOUNDS.put(CatSoundVariants.SoundSet.CLASSIC, catDirect("minecraft:entity.cat.ambient", "minecraft:entity.baby_cat.ambient"));
                    WOLF_SOUNDS.put(WolfSoundVariants.SoundSet.CLASSIC, wolfDirect("minecraft:entity.wolf.ambient", "minecraft:entity.baby_wolf.ambient"));
                    CHICKEN_SOUNDS.put(ChickenSoundVariants.SoundSet.CLASSIC, chickenDirect("minecraft:entity.chicken", "minecraft:entity.baby_chicken"));
                }
                public static void removeClassic() { CAT_SOUNDS.remove(CatSoundVariants.SoundSet.CLASSIC); }
                public static void replaceRegistryCanonical() {
                    Registry.replaceForTest(
                        BuiltInRegistries.SOUND_EVENT,
                        Identifier.parse("minecraft:entity.cat.ambient"),
                        new SoundEvent("minecraft:entity.cat.ambient")
                    );
                }
                public static void replaceRegistryObject() { BuiltInRegistries.replaceSoundRegistryObjectForTest(); }
            }
        """)
    }

    private fun sources(project: Path): List<Path> {
        put(project, "gradle.properties", "mod_id=example\n")
        return listOf(
            put(project, "src/main/java/example/Sounds.java", """
                package example;
                import net.minecraft.sounds.SoundEvent;
                import net.minecraft.sounds.SoundEvents;
                public class Sounds {
                    public static Object[] snapshot() {
                        return new Object[] {
                            /* qualified-cat */ SoundEvents.CAT_AMBIENT,
                            SoundEvents.CAT_AMBIENT,
                            SoundEvents.CHICKEN_AMBIENT,
                            SoundEvents.CHICKEN_HURT,
                            SoundEvents.CHICKEN_DEATH,
                            accept(/* qualified-eat */ SoundEvents.GENERIC_EAT),
                            accept(SoundEvents.ITEM_BREAK),
                            OtherSoundEvents.CAT_AMBIENT,
                            CAT_AMBIENT(),
                            new WOLF_AMBIENT()
                        };
                    }
                    static SoundEvent accept(SoundEvent sound) { return sound; }
                    static SoundEvent CAT_AMBIENT() { return OtherSoundEvents.CAT_AMBIENT; }
                    static final class WOLF_AMBIENT {}
                }
                final class OtherSoundEvents {
                    static final SoundEvent CAT_AMBIENT = new SoundEvent("minecraft:other.cat.ambient");
                }
            """),
            put(project, "src/main/java/example/Imported.java", """
                package example;
                import static net.minecraft.sounds.SoundEvents.CAT_AMBIENT;
                public class Imported { public static Object read() { return /* single-static */ CAT_AMBIENT; } }
            """),
            put(project, "src/main/java/example/Wildcard.java", """
                package example;
                import net.minecraft.sounds.SoundEvent;
                import static net.minecraft.sounds.SoundEvents.*;
                public class Wildcard {
                    static SoundEvent accept(SoundEvent sound) { return sound; }
                    public static Object[] read() { return new Object[] { /* wildcard */ WOLF_AMBIENT, accept(/* static-eat */ GENERIC_EAT) }; }
                }
            """)
        )
    }

    private fun fixture(project: Path, api: Path, files: List<Path>): Fixture {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = files.map { file ->
            val result = parser.parse(file)
            assertTrue(result.isSuccessful, result.problems.joinToString("\n"))
            LexicalPreservingPrinter.setup(result.result.orElseThrow())
        }
        return Fixture(project, api, files, units, solver, parser)
    }

    private fun migrate(fixture: Fixture): Neo2612SoundConstants {
        val migration = Neo2612SoundConstants(fixture.project, fixture.units, fixture.solver)
        val planned = fixture.units.map(migration::plan)
        planned.flatten().forEach { it() }
        fixture.files.zip(fixture.units).forEach { (file, unit) ->
            val (printed, _) = Neo2612PrintedSource.restoreLostComments(
                unit, LexicalPreservingPrinter.print(unit), fixture.parser
            )
            Neo2612PrintedSource.verify(unit, printed, fixture.parser)
            file.writeText(printed)
        }
        migration.generated().forEach { (file, source) -> file.also { it.parent.createDirectories() }.writeText(source) }
        return migration
    }

    private fun compile(project: Path, api: Path, name: String): URLClassLoader {
        val classes = temp.resolve("classes-$name").createDirectories()
        val roots = listOf(project.resolve("src/main/java"), api)
        val files = roots.flatMap { root -> Files.walk(root).use { paths -> paths.filter { it.extension == "java" }.toList() } }
        val diagnostics = ByteArrayOutputStream()
        val result = ToolProvider.getSystemJavaCompiler().run(
            null, diagnostics, diagnostics,
            *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()
        )
        assertEquals(0, result, diagnostics.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null)
    }

    private fun reads(loader: ClassLoader): Reads {
        val qualified = loader.loadClass("example.Sounds").getMethod("snapshot").invoke(null) as Array<Any>
        val imported = loader.loadClass("example.Imported").getMethod("read").invoke(null)
        val wildcard = loader.loadClass("example.Wildcard").getMethod("read").invoke(null) as Array<Any>
        return Reads(qualified, imported, wildcard)
    }

    private fun ids(values: List<Any>): List<String> = values.map { value ->
        value.javaClass.getMethod("id").invoke(value) as String
    }

    private fun failureText(failure: Throwable): String {
        val messages = mutableListOf<String>()
        var current: Throwable? = failure
        while (current != null) {
            current.message?.let(messages::add)
            current = current.cause
        }
        return messages.joinToString("\n")
    }

    private fun assertGuardFailure(loader: ClassLoader, mutation: String, expectedMessage: String) {
        loader.loadClass("net.minecraft.sounds.SoundEvents").getMethod(mutation).invoke(null)
        val failure = assertFailsWith<InvocationTargetException> { reads(loader) }
        val text = failureText(failure)
        assertTrue(text.contains("LegacySoundEvents.CAT_AMBIENT rejected the 26.1.2 runtime contract"), text)
        assertTrue(text.contains(expectedMessage), text)
    }

    @Test fun `source sound fields keep ids identity imports comments and reject noncanonical pre initialization state`() {
        val project = temp.resolve("project").createDirectories()
        val api = temp.resolve("api").createDirectories()
        oldApi(api)
        val files = sources(project)
        val expectedIds = listOf(
            "minecraft:entity.cat.ambient",
            "minecraft:entity.wolf.ambient",
            "minecraft:entity.chicken.ambient",
            "minecraft:entity.chicken.hurt",
            "minecraft:entity.chicken.death",
            "minecraft:entity.generic.eat",
            "minecraft:entity.item.break"
        )
        compile(project, api, "before").use { loader ->
            val before = reads(loader)
            assertEquals(expectedIds, ids(before.legacyValues()))
            assertSame(before.qualified[0], before.qualified[1])
            assertSame(before.qualified[0], before.imported)
            assertSame(before.qualified[5], before.wildcard[1])
        }

        val migration = migrate(fixture(project, api, files))
        assertTrue(
            Neo2612SoundConstants.names.containsAll(
                listOf(
                    "net.minecraft.sounds.SoundEvents.CAT_AMBIENT",
                    "net.minecraft.sounds.SoundEvents.WOLF_AMBIENT",
                    "net.minecraft.sounds.SoundEvents.CHICKEN_AMBIENT",
                    "net.minecraft.sounds.SoundEvents.CHICKEN_HURT",
                    "net.minecraft.sounds.SoundEvents.CHICKEN_DEATH",
                    "net.minecraft.sounds.SoundEvents.GENERIC_EAT",
                    "net.minecraft.sounds.SoundEvents.ITEM_BREAK"
                )
            ),
            Neo2612SoundConstants.names.toString()
        )
        val sounds = files[0].readText()
        val imported = files[1].readText()
        val wildcard = files[2].readText()
        assertTrue(sounds.contains("LegacySoundEvents.CAT_AMBIENT"), sounds)
        assertEquals(1, Regex("qualified-cat").findAll(sounds).count(), sounds)
        assertTrue(sounds.contains("SoundEvents.GENERIC_EAT.value()"), sounds)
        assertTrue(sounds.contains("accept(SoundEvents.ITEM_BREAK.value())"), sounds)
        assertTrue(sounds.contains("OtherSoundEvents.CAT_AMBIENT"), sounds)
        assertTrue(sounds.contains("CAT_AMBIENT()"), sounds)
        assertTrue(sounds.contains("new WOLF_AMBIENT()"), sounds)
        assertEquals(1, Regex("qualified-eat").findAll(sounds).count(), sounds)
        assertTrue(imported.contains("import static com.modporter.generated.example.v2612.sounds.LegacySoundEvents.CAT_AMBIENT;"), imported)
        assertEquals(1, Regex("single-static").findAll(imported).count(), imported)
        assertTrue(wildcard.contains("import static net.minecraft.sounds.SoundEvents.*;"), wildcard)
        assertTrue(wildcard.contains("com.modporter.generated.example.v2612.sounds.LegacySoundEvents.WOLF_AMBIENT"), wildcard)
        assertTrue(wildcard.contains("GENERIC_EAT.value()"), wildcard)
        assertEquals(1, Regex("static-eat").findAll(wildcard).count(), wildcard)
        val helper = migration.generated().values.single()
        assertTrue(helper.startsWith("// SPDX-License-Identifier: Apache-2.0"), helper)
        listOf("CAT_AMBIENT", "WOLF_AMBIENT", "CHICKEN_AMBIENT", "CHICKEN_HURT", "CHICKEN_DEATH").forEach {
            assertTrue(helper.contains("public static final SoundEvent $it = requireCanonical"), helper)
        }
        assertTrue(helper.contains("requireClassicEntry(\"CAT_AMBIENT\""), helper)
        assertTrue(helper.contains("BuiltInRegistries.REGISTRY.getValue(Identifier.withDefaultNamespace(\"sound_event\"))"), helper)
        assertTrue(helper.contains("rootSoundRegistry != BuiltInRegistries.SOUND_EVENT"), helper)
        assertTrue(helper.contains("BuiltInRegistries.SOUND_EVENT.get(expectedKey)"), helper)
        assertTrue(helper.contains("candidateHolder != canonicalHolder || candidate != canonical"), helper)
        assertFalse(helper.contains("Registry.register"), helper)
        assertFalse(helper.contains("registerForHolder"), helper)
        assertFalse(helper.contains(".location()"), helper)
        assertFalse(helper.contains(".id()"), helper)
        assertFalse(helper.contains("candidate.equals"), helper)
        assertFalse(helper.contains("canonical.equals"), helper)
        assertFalse(helper.contains("babySounds()"), helper)
        val notes = migration.notes()
        assertEquals(10, notes.count { it.section == "Sound constants" }, notes.toString())
        assertEquals(1, notes.count { it.section == "Classic sound identity" }, notes.toString())

        targetApi(api)
        compile(project, api, "after").use { loader ->
            val soundEvents = loader.loadClass("net.minecraft.sounds.SoundEvents")
            val rootRegistrySizeBeforeHelper = soundEvents.getMethod("rootRegistrySize").invoke(null)
            val soundRegistrySizeBeforeHelper = soundEvents.getMethod("registrySize").invoke(null)
            val after = reads(loader)
            assertEquals(
                rootRegistrySizeBeforeHelper, soundEvents.getMethod("rootRegistrySize").invoke(null),
                "LegacySoundEvents initialization must not register another root registry"
            )
            assertEquals(
                soundRegistrySizeBeforeHelper, soundEvents.getMethod("registrySize").invoke(null),
                "LegacySoundEvents initialization must not register another sound event"
            )
            assertEquals(expectedIds, ids(after.legacyValues()))
            val expected = loader.loadClass("net.minecraft.sounds.SoundEvents").getMethod("expected").invoke(null) as Array<Any>
            after.legacyValues().zip(expected.asList()).forEach { (actual, native) -> assertSame(native, actual) }
            assertSame(after.qualified[0], after.qualified[1])
            assertSame(after.qualified[0], after.imported)
            assertSame(after.qualified[5], after.wildcard[1])
            loader.loadClass("net.minecraft.sounds.SoundEvents").getMethod("replaceClassicWrongIds").invoke(null)
            val reread = reads(loader)
            after.legacyValues().zip(reread.legacyValues()).forEach { (first, second) -> assertSame(first, second) }
            assertEquals(expectedIds, ids(reread.legacyValues()))
        }

        compile(project, api, "before-helper-same-id-object-mutation").use { loader ->
            assertGuardFailure(loader, "replaceClassicSameIds", "registered as null instead of the exact legacy registry id minecraft:entity.cat.ambient")
        }
        compile(project, api, "before-helper-wrong-id-mutation").use { loader ->
            assertGuardFailure(loader, "replaceClassicWrongIds", "registered as minecraft:replacement.cat.ambient instead of the exact legacy registry id minecraft:entity.cat.ambient")
        }
        compile(project, api, "before-helper-missing-entry").use { loader ->
            assertGuardFailure(loader, "removeClassic", "the CLASSIC map entry is missing")
        }
        compile(project, api, "before-helper-registry-entry-replacement").use { loader ->
            assertGuardFailure(loader, "replaceRegistryCanonical", "registered as null instead of the exact legacy registry id minecraft:entity.cat.ambient")
        }
        compile(project, api, "before-helper-registry-object-replacement").use { loader ->
            assertGuardFailure(loader, "replaceRegistryObject", "BuiltInRegistries.SOUND_EVENT is not the root registry's current canonical sound-event registry object")
        }
    }

    @Test fun `old holder field is not unwrapped and a value scoped static read refuses without edits`() {
        val holderProject = temp.resolve("holder-project").createDirectories()
        val holderApi = temp.resolve("holder-api").createDirectories()
        oldApi(holderApi, holderEat = true)
        put(holderProject, "gradle.properties", "mod_id=holder\n")
        val holderFile = put(holderProject, "src/main/java/example/HolderReader.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import static net.minecraft.sounds.SoundEvents.GENERIC_EAT;
            class HolderReader {
                Holder.Reference<SoundEvent> qualified() { return SoundEvents.GENERIC_EAT; }
                Holder.Reference<SoundEvent> imported() { return GENERIC_EAT; }
            }
        """)
        val holderFixture = fixture(holderProject, holderApi, listOf(holderFile))
        val holderMigration = migrate(holderFixture)
        val holderText = holderFile.readText()
        assertFalse(holderText.contains(".value()"), holderText)
        assertTrue(holderText.contains("return SoundEvents.GENERIC_EAT;"), holderText)
        assertTrue(holderText.contains("return GENERIC_EAT;"), holderText)
        assertTrue(holderMigration.generated().isEmpty())
        assertTrue(holderMigration.notes().isEmpty())

        val refusalProject = temp.resolve("refusal-project").createDirectories()
        val refusalApi = temp.resolve("refusal-api").createDirectories()
        oldApi(refusalApi)
        put(refusalProject, "gradle.properties", "mod_id=refusal\n")
        val refusalFile = put(refusalProject, "src/main/java/example/Refusal.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            class Refusal {
                static int evaluations;
                static SoundEvents sideEffect() { evaluations++; return null; }
                SoundEvent otherwiseValid() { return SoundEvents.CAT_AMBIENT; }
                SoundEvent read() { return sideEffect().CAT_AMBIENT; }
            }
        """)
        val refusal = fixture(refusalProject, refusalApi, listOf(refusalFile))
        val before = LexicalPreservingPrinter.print(refusal.units.single())
        val migration = Neo2612SoundConstants(refusal.project, refusal.units, refusal.solver)
        val failure = assertFailsWith<IllegalArgumentException> { migration.plan(refusal.units.single()) }
        assertTrue(failure.message.orEmpty().contains("value expression whose evaluation cannot be dropped"), failure.message)
        assertEquals(before, LexicalPreservingPrinter.print(refusal.units.single()))
        assertTrue(migration.generated().isEmpty())
        assertTrue(migration.notes().isEmpty())
    }

    @Test fun `direct SoundEvents renames rewrite LEASH_KNOT constants to LEAD constants without helper`() {
        val project = temp.resolve("leash-sound-project").createDirectories()
        val api = temp.resolve("leash-sound-api").createDirectories()
        oldApi(api)
        put(api, "net/minecraft/sounds/SoundEvents.java", """
            package net.minecraft.sounds;
            public final class SoundEvents {
                public static final SoundEvent LEASH_KNOT_PLACE = null;
                public static final SoundEvent LEASH_KNOT_BREAK = null;
            }
        """)
        put(project, "gradle.properties", "mod_id=leash\n")
        val file = put(project, "src/main/java/example/LeashUser.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import static net.minecraft.sounds.SoundEvents.LEASH_KNOT_BREAK;
            class LeashUser {
                SoundEvent place() { return SoundEvents.LEASH_KNOT_PLACE; }
                SoundEvent breakSound() { return LEASH_KNOT_BREAK; }
            }
        """)
        val fx = fixture(project, api, listOf(file))
        val migration = migrate(fx)
        val out = file.readText()
        assertTrue(out.contains("SoundEvents.LEAD_TIED"), out)
        assertTrue(out.contains("import static net.minecraft.sounds.SoundEvents.LEAD_BREAK;"), out)
        assertTrue(out.contains("return LEAD_BREAK;"), out)
        assertTrue(migration.generated().isEmpty())
    }
}
