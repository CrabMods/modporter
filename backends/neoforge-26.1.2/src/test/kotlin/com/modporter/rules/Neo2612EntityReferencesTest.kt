package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612EntityReferences
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612EntityReferencesTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val parser: JavaParser,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val original: Map<String, String>
    )

    private data class Applied(
        val planner: Neo2612EntityReferences,
        val mixins: Neo2612GeneratedMixins,
        val printed: Map<String, String>
    )

    @Test fun `exact calls and owner write retain source nodes and lexical comments`() {
        val fixture = fixture("nodes")
        val calls = fixture.units.flatMap { it.findAll(MethodCallExpr::class.java) }
            .filter { it.nameAsString == "setLastHurtByPlayer" }
        assertEquals(2, calls.size)
        val receivers = calls.map { it.scope.orElseThrow() }
        val arguments = calls.map { it.arguments.single() }
        val assignment = fixture.units.flatMap { it.findAll(AssignExpr::class.java) }
            .single { it.target.toString().endsWith(".owner") }
        val fieldTarget = assignment.target
        val ownerRhs = assignment.value
        val applied = apply(fixture)

        calls.forEachIndexed { index, call ->
            assertEquals("com.modporter.generated.example.v2612.entityrefs.LegacyEntityReferences", call.scope.orElseThrow().toString())
            assertSame(receivers[index], call.arguments[0])
            assertSame(arguments[index], call.arguments[1])
        }
        assertSame(fieldTarget, assignment.target)
        val ownerWrapper = assignment.value.asMethodCallExpr()
        assertEquals("primedTntOwner", ownerWrapper.nameAsString)
        assertSame(ownerRhs, ownerWrapper.arguments.single())
        assertTrue(fixture.units.all { applied.planner.lateActions(it).isEmpty() })
        assertTrue(applied.mixins.registered(fixture.root).isEmpty())

        val scenario = applied.printed.getValue("example/Scenario.java")
        assertContains(scenario, "// receiver then argument, followed by the receiver age read")
        assertContains(scenario, "LegacyEntityReferences.setLastHurtByPlayer(receiver(), argument())")
        assertContains(scenario, "bombReceiver(bomb).owner = com.modporter.generated.example.v2612.entityrefs.LegacyEntityReferences.primedTntOwner(ownerArgument(value))")
        val helper = applied.planner.generated().values.single()
        assertTrue(helper.startsWith("// SPDX-License-Identifier: Apache-2.0\n"), helper)
        assertEquals(1, Regex("SPDX-License-Identifier: Apache-2.0").findAll(helper).count())
        assertContains(helper, "receiver.setLastHurtByPlayer(player, receiver.tickCount);")
        assertContains(helper, "return EntityReference.of(owner);")
        val notes = applied.planner.notes().joinToString("\n") { it.text }
        assertContains(notes, "Migrated 2 source-bound setLastHurtByPlayer(Player) call(s)")
        assertContains(notes, "Migrated 1 simple source-bound PrimedTnt#owner write(s)")
    }

    @Test fun `compiled old and target models agree on immediate null timing order age and identity`() {
        val fixture = fixture("differential")
        val applied = apply(fixture)
        val old = compileAndInvoke("old-immediate", fixture.original + oldApi(), "immediate")
        val generated = applied.planner.generated().entries.single()
        val generatedRelative = fixture.root.relativize(generated.key).toString().replace('\\', '/').removePrefix("src/main/java/")
        val target = compileAndInvoke(
            "target-immediate",
            applied.printed + targetApi() + (generatedRelative to generated.value),
            "immediate"
        )

        assertEquals(old, target)
        assertEquals("RA:37:true:0:true:NRA:BO:true:0", target)
    }

    @Test fun `compiled target model exposes the documented native save and resolution lifetime difference`() {
        val fixture = fixture("lifecycle")
        val applied = apply(fixture)
        val generated = applied.planner.generated().entries.single()
        val generatedRelative = fixture.root.relativize(generated.key).toString().replace('\\', '/').removePrefix("src/main/java/")
        val old = compileAndInvoke("old-lifecycle", fixture.original + oldApi(), "lifecycle")
        val target = compileAndInvoke(
            "target-lifecycle",
            applied.printed + targetApi() + (generatedRelative to generated.value),
            "lifecycle"
        )

        assertEquals("0:true:false", old)
        assertEquals("2:false:true", target)
        val notes = applied.planner.notes().joinToString("\n") { it.text }
        assertContains(notes, "not old strong-pointer identity or lifetime parity")
        assertContains(notes, "stores and saves an EntityReference")
    }

    @Test fun `method references super calls project overrides target collisions and uuid overrides refuse before mutation`() {
        fun refusal(name: String, extra: Map<String, String>, fragment: String) {
            val fixture = fixture(name, scenarioSources() + extra)
            val before = fixture.units.map { LexicalPreservingPrinter.print(it) }
            val failure = assertFailsWith<IllegalArgumentException> {
                Neo2612EntityReferences(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
            }
            assertContains(failure.message.orEmpty(), fragment)
            assertEquals(before, fixture.units.map { LexicalPreservingPrinter.print(it) })
        }

        refusal("method-reference", mapOf("example/BadReference.java" to """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            final class BadReference { Consumer<Player> bind(LivingEntity value) { return value::setLastHurtByPlayer; } }
        """), "method references need an explicit capture transport")
        refusal("super-call", mapOf("example/BadSuper.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            final class BadSuper extends LivingEntity { void call(Player player) { super.setLastHurtByPlayer(player); } }
        """), "special dispatch")
        refusal("old-override", mapOf("example/BadOverride.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            class BadOverride extends LivingEntity { @Override public void setLastHurtByPlayer(Player player) {} }
        """), "old virtual dispatch")
        refusal("target-collision", mapOf("example/BadCollision.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            class BadCollision extends LivingEntity { public void setLastHurtByPlayer(Player player, int time) {} }
        """), "target native descriptor")
        refusal("uuid-override", mapOf("example/BadUuid.java" to """
            package example;
            import java.util.UUID;
            import net.minecraft.world.entity.LivingEntity;
            class BadUuid extends LivingEntity { @Override public UUID getUUID() { return super.getUUID(); } }
        """), "save/removal callbacks")
    }

    @Test fun `owner reads compound writes super selection and generated type collisions refuse before mutation`() {
        fun refusal(name: String, extra: Map<String, String>, fragment: String) {
            val fixture = fixture(name, scenarioSources() + extra)
            val before = fixture.units.map { LexicalPreservingPrinter.print(it) }
            val failure = assertFailsWith<IllegalArgumentException> {
                Neo2612EntityReferences(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
            }
            assertContains(failure.message.orEmpty(), fragment)
            assertEquals(before, fixture.units.map { LexicalPreservingPrinter.print(it) })
        }

        refusal("owner-read", mapOf("example/BadRead.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.item.PrimedTnt;
            final class BadRead extends PrimedTnt { LivingEntity read() { return this.owner; } }
        """), "reads need an explicit resolution transport")
        refusal("owner-compound", mapOf("example/BadCompound.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.item.PrimedTnt;
            final class BadCompound extends PrimedTnt { void write(LivingEntity value) { this.owner += value; } }
        """), "compound writes are not supported")
        refusal("owner-super", mapOf("example/BadOwnerSuper.java" to """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.item.PrimedTnt;
            final class BadOwnerSuper extends PrimedTnt { void write(LivingEntity value) { super.owner = value; } }
        """), "special field selection")
        refusal("helper-collision", mapOf(
            "com/modporter/generated/example/v2612/entityrefs/LegacyEntityReferences.java" to """
                package com.modporter.generated.example.v2612.entityrefs;
                public final class LegacyEntityReferences {}
            """
        ), "collides with project type")
    }

    @Test fun `a completed plan is stable when inspected again`() {
        val fixture = fixture("second-pass")
        apply(fixture)
        val before = fixture.units.map { LexicalPreservingPrinter.print(it) }
        val second = Neo2612EntityReferences(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
        assertTrue(fixture.units.all { second.plan(it).isEmpty() })
        assertTrue(second.generated().isEmpty())
        assertTrue(second.notes().isEmpty())
        assertEquals(before, fixture.units.map { LexicalPreservingPrinter.print(it) })
    }

    @Test fun `a direct UUID owner fallback keeps the authored entity getter`() {
        val fallback = """
            package example;
            import java.util.UUID;
            import net.minecraft.world.entity.LivingEntity;
            class AliasedActor extends LivingEntity {
                private UUID owner;
                AliasedActor(UUID owner) { super(owner); this.owner = owner; }
                @Override public UUID getUUID() { return owner == null ? super.getUUID() : this.owner; }
            }
        """.trimIndent()
        val source = "example/AliasedActor.java"
        val applied = apply(fixture("uuid-field-fallback", scenarioSources() + (source to fallback)))
        assertEquals(fallback, applied.printed.getValue(source).trim())
        assertTrue(applied.planner.generated().isNotEmpty())
    }
    @Test fun `unrelated same named methods and fields remain untouched`() {
        val sources = mapOf("example/Unrelated.java" to """
            package example;
            import net.minecraft.world.entity.player.Player;
            final class Unrelated {
                Object owner;
                void setLastHurtByPlayer(Player player) { this.owner = player; }
            }
        """)
        val fixture = fixture("unrelated", sources)
        val before = fixture.units.map { LexicalPreservingPrinter.print(it) }
        val planner = Neo2612EntityReferences(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
        assertTrue(fixture.units.all { planner.plan(it).isEmpty() })
        assertTrue(planner.generated().isEmpty())
        assertTrue(planner.notes().isEmpty())
        assertEquals(before, fixture.units.map { LexicalPreservingPrinter.print(it) })
    }

    private fun apply(fixture: Fixture): Applied {
        val mixins = Neo2612GeneratedMixins()
        val planner = Neo2612EntityReferences(fixture.root, fixture.units, fixture.solver, mixins)
        fixture.units.forEach { unit -> planner.plan(unit).forEach { action -> action() } }
        fixture.units.forEach { unit -> planner.lateActions(unit).forEach { action -> action() } }
        val printed = fixture.units.associate { unit ->
            val relative = fixture.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
            val raw = LexicalPreservingPrinter.print(unit)
            val restored = Neo2612PrintedSource.restoreLostComments(unit, raw, fixture.parser).first
            Neo2612PrintedSource.verify(unit, restored, fixture.parser)
            relative to restored
        }
        return Applied(planner, mixins, printed)
    }

    private fun fixture(name: String, sources: Map<String, String> = scenarioSources()): Fixture {
        val root = temp.resolve(name).createDirectories()
        root.resolve("gradle.properties").writeText("mod_id=example\n")
        val apiRoot = root.resolve("api")
        val sourceRoot = root.resolve("src/main/java")
        oldApi().forEach { (relative, text) ->
            apiRoot.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
        }
        val files = sources.map { (relative, text) ->
            sourceRoot.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
        }
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = files.map { file -> LexicalPreservingPrinter.setup(parser.parse(file).result.orElseThrow()) }
        return Fixture(root, parser, units, solver, sources.mapValues { it.value.trimIndent() })
    }

    private fun compileAndInvoke(label: String, sources: Map<String, String>, method: String): String {
        val root = temp.resolve("runtime-$label").createDirectories()
        val sourceRoot = root.resolve("src").createDirectories()
        sources.forEach { (relative, text) ->
            sourceRoot.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
        }
        val classes = root.resolve("classes").createDirectories()
        val files = Files.walk(sourceRoot).use { stream -> stream.filter { it.extension == "java" }.toList() }
        val diagnostics = java.io.ByteArrayOutputStream()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(
            0,
            compiler.run(
                null,
                diagnostics,
                diagnostics,
                *(listOf("-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()
            ),
            diagnostics.toString("UTF-8")
        )
        return java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.Scenario").getMethod(method).invoke(null).toString()
        }
    }

    private fun scenarioSources(): Map<String, String> = mapOf("example/Scenario.java" to """
        package example;

        import java.util.UUID;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.item.PrimedTnt;
        import net.minecraft.world.entity.player.Player;

        public final class Scenario {
            static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000123");
            static final LivingEntity TARGET = new LivingEntity(UUID.fromString("00000000-0000-0000-0000-000000000111"));
            static Player PLAYER = new Player(UUID.fromString("00000000-0000-0000-0000-000000000222"));
            static String trace = "";

            static LivingEntity receiver() { trace += "R"; return TARGET; }
            static LivingEntity nullReceiver() { trace += "R"; return null; }
            static Player argument() { trace += "A"; TARGET.tickCount = 37; return PLAYER; }
            static Bomb bombReceiver(Bomb bomb) { trace += "B"; return bomb; }
            static LivingEntity ownerArgument(LivingEntity value) { trace += "O"; return value; }

            // receiver then argument, followed by the receiver age read
            static void first() { receiver().setLastHurtByPlayer(argument()); }
            static void second(LivingEntity target, Player player) { target.setLastHurtByPlayer(player); }
            static void assign(Bomb bomb, LivingEntity value) { bombReceiver(bomb).owner = ownerArgument(value); }

            public static String immediate() {
                trace = "";
                PLAYER = new Player(UUID.fromString("00000000-0000-0000-0000-000000000222"));
                PLAYER.uuidCalls = 0;
                TARGET.tickCount = 4;
                first();
                String firstTrace = trace;
                int remembered = TARGET.lastHurtMemory();
                boolean identity = TARGET.lastHurtPlayer() == PLAYER;
                int uuidCalls = PLAYER.uuidCalls;
                TARGET.tickCount = 9;
                second(TARGET, null);
                boolean nullable = TARGET.lastHurtPlayer() == null;
                trace = "N";
                try { second(nullReceiver(), argument()); }
                catch (NullPointerException expected) {}
                String nullTrace = trace;
                trace = "";
                Bomb bomb = new Bomb();
                CountingLiving owner = new CountingLiving(ID);
                assign(bomb, owner);
                return firstTrace + ":" + remembered + ":" + identity + ":" + uuidCalls + ":" + nullable + ":" +
                    nullTrace + ":" + trace + ":" + (bomb.currentOwner() == owner) + ":" + owner.uuidCalls;
            }

            public static String lifecycle() {
                Bomb bomb = new Bomb();
                CountingLiving oldOwner = new CountingLiving(ID);
                assign(bomb, oldOwner);
                TARGET.tickCount = 5;
                PLAYER = new Player(UUID.fromString("00000000-0000-0000-0000-000000000333"));
                second(TARGET, PLAYER);
                bomb.nativeSaveOwner();
                TARGET.nativeSaveLastHurt();
                int callbacks = oldOwner.uuidCalls + PLAYER.uuidCalls;
                oldOwner.removed = true;
                CountingLiving replacement = new CountingLiving(ID);
                return callbacks + ":" + (bomb.currentOwner() == oldOwner) + ":" + (bomb.currentOwner() == replacement);
            }

            public static class CountingLiving extends LivingEntity {
                public CountingLiving(UUID id) { super(id); }
            }

            public static final class Bomb extends PrimedTnt {}
        }
    """)

    private fun oldApi(): Map<String, String> = mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import java.util.UUID;
            public class Entity {
                public int tickCount;
                public int uuidCalls;
                public boolean removed;
                private final UUID uuid;
                public Entity() { this(UUID.randomUUID()); }
                public Entity(UUID uuid) { this.uuid = uuid; }
                public UUID getUUID() { uuidCalls++; return uuid; }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            import java.util.UUID;
            import net.minecraft.world.entity.player.Player;
            public class LivingEntity extends Entity {
                private Player lastHurtByPlayer;
                private int lastHurtByPlayerTime;
                public LivingEntity() { super(); }
                public LivingEntity(UUID uuid) { super(uuid); }
                public void setLastHurtByPlayer(Player player) {
                    this.lastHurtByPlayer = player;
                    this.lastHurtByPlayerTime = this.tickCount;
                }
                public Player lastHurtPlayer() { return lastHurtByPlayer; }
                public int lastHurtMemory() { return lastHurtByPlayerTime; }
                public void nativeSaveLastHurt() {}
            }
        """,
        "net/minecraft/world/entity/player/Player.java" to """
            package net.minecraft.world.entity.player;
            import java.util.UUID;
            public class Player extends net.minecraft.world.entity.LivingEntity {
                public Player() { super(); }
                public Player(UUID uuid) { super(uuid); }
            }
        """,
        "net/minecraft/world/entity/item/PrimedTnt.java" to """
            package net.minecraft.world.entity.item;
            import net.minecraft.world.entity.LivingEntity;
            public class PrimedTnt extends net.minecraft.world.entity.Entity {
                public LivingEntity owner;
                public LivingEntity currentOwner() { return owner; }
                public void nativeSaveOwner() {}
            }
        """
    )

    private fun targetApi(): Map<String, String> = mapOf(
        "net/minecraft/world/entity/Entity.java" to """
            package net.minecraft.world.entity;
            import java.util.*;
            public class Entity {
                private static final Map<UUID,Entity> LIVE = new HashMap<>();
                public int tickCount;
                public int uuidCalls;
                public boolean removed;
                private final UUID uuid;
                public Entity() { this(UUID.randomUUID()); }
                public Entity(UUID uuid) { this.uuid = uuid; LIVE.put(uuid, this); }
                public UUID getUUID() { uuidCalls++; return uuid; }
                public static Entity lookup(UUID uuid) { return LIVE.get(uuid); }
            }
        """,
        "net/minecraft/world/entity/EntityReference.java" to """
            package net.minecraft.world.entity;
            import java.util.UUID;
            public final class EntityReference<T extends Entity> {
                private T entity;
                private UUID uuid;
                private EntityReference(T entity) { this.entity = entity; }
                private EntityReference(UUID uuid) { this.uuid = uuid; }
                public static <T extends Entity> EntityReference<T> of(T entity) {
                    return entity == null ? null : new EntityReference<>(entity);
                }
                public static <T extends Entity> EntityReference<T> of(UUID uuid) { return new EntityReference<>(uuid); }
                public UUID getUUID() { return entity == null ? uuid : entity.getUUID(); }
                @SuppressWarnings("unchecked") public T getEntity(Class<T> type) {
                    if (entity != null && !entity.removed) return entity;
                    if (entity != null) { uuid = entity.getUUID(); entity = null; }
                    Entity resolved = Entity.lookup(uuid);
                    if (resolved != null && !resolved.removed && type.isInstance(resolved)) entity = (T) resolved;
                    return entity;
                }
                public void store() { getUUID(); }
            }
        """,
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            import java.util.UUID;
            import net.minecraft.world.entity.player.Player;
            public class LivingEntity extends Entity {
                private EntityReference<Player> lastHurtByPlayer;
                private int lastHurtByPlayerMemoryTime;
                public LivingEntity() { super(); }
                public LivingEntity(UUID uuid) { super(uuid); }
                public void setLastHurtByPlayer(Player player, int timeToRemember) {
                    this.lastHurtByPlayer = EntityReference.of(player);
                    this.lastHurtByPlayerMemoryTime = timeToRemember;
                }
                public Player lastHurtPlayer() { return lastHurtByPlayer == null ? null : lastHurtByPlayer.getEntity(Player.class); }
                public int lastHurtMemory() { return lastHurtByPlayerMemoryTime; }
                public void nativeSaveLastHurt() { if (lastHurtByPlayer != null) lastHurtByPlayer.store(); }
            }
        """,
        "net/minecraft/world/entity/player/Player.java" to """
            package net.minecraft.world.entity.player;
            import java.util.UUID;
            public class Player extends net.minecraft.world.entity.LivingEntity {
                public Player() { super(); }
                public Player(UUID uuid) { super(uuid); }
            }
        """,
        "net/minecraft/world/entity/item/PrimedTnt.java" to """
            package net.minecraft.world.entity.item;
            import net.minecraft.world.entity.EntityReference;
            import net.minecraft.world.entity.LivingEntity;
            public class PrimedTnt extends net.minecraft.world.entity.Entity {
                public EntityReference<LivingEntity> owner;
                public LivingEntity currentOwner() { return owner == null ? null : owner.getEntity(LivingEntity.class); }
                public void nativeSaveOwner() { if (owner != null) owner.store(); }
            }
        """
    )
}
