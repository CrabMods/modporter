package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612WeatherData
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612WeatherDataTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val units: List<CompilationUnit>,
        val mixins: Neo2612GeneratedMixins,
        val rule: Neo2612WeatherData
    )

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also { file ->
        file.parent.createDirectories()
        file.writeText(text.trimIndent())
    }

    private fun fixture(
        name: String,
        sources: Map<String, String>,
        apiExtra: Map<String, String> = emptyMap(),
        modId: Boolean = true,
        claimExistingWeather: Boolean = false
    ): Fixture {
        val root = temp.resolve(name).createDirectories()
        if (modId) put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        val apiSources = linkedMapOf(
            "net/minecraft/world/level/storage/LevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface LevelData {
                    boolean isRaining();
                    boolean isThundering();
                    void setRaining(boolean value);
                }
            """,
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level {
                    public net.minecraft.world.level.storage.LevelData getLevelData() { return null; }
                }
            """
        )
        (apiSources + apiExtra).forEach { (path, source) -> put(api, path, source) }
        sources.forEach { (path, source) -> put(root, "src/main/java/$path", source) }

        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, configuration))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = sources.values.map { source ->
            LexicalPreservingPrinter.setup(parser.parse(source.trimIndent()).result.orElseThrow())
        }
        val mixins = Neo2612GeneratedMixins()
        val existing = com.modporter.rules.neoforge1211to2612.Neo2612GeneralContracts()
        return Fixture(root, units, mixins, Neo2612WeatherData(root, units, solver, mixins,
            claimedCall = { claimExistingWeather && existing.ownsWeatherCall(it, solver) }))
    }

    @Test fun `existing server level weather plans retain sole ownership`() {
        val fixture = fixture("existing-server-owner", mapOf("example/Use.java" to """
            package example;
            class Use {
                boolean run(net.minecraft.server.level.ServerLevel level) { return level.getLevelData().isRaining(); }
            }
        """), apiExtra = mapOf("net/minecraft/server/level/ServerLevel.java" to """
            package net.minecraft.server.level;
            public class ServerLevel extends net.minecraft.world.level.Level {}
        """), claimExistingWeather = true)
        assertTrue(fixture.rule.plan(fixture.units.single()).isEmpty())
        assertTrue(fixture.rule.generated().isEmpty())
        assertTrue(fixture.mixins.registered(fixture.root).isEmpty())
    }

    @Test fun `intersection bounded generic helper inside enum lambda resolves level weather cleanly`() {
        val fixture = fixture(
            "enum-intersection-weather",
            mapOf("example/GolemRules.java" to """
                package example;
                import java.util.function.Predicate;
                public enum GolemRules {
                    THUNDER(e -> e.asMob().level().isThundering());
                    private final Predicate<IHelper> predicate;
                    GolemRules(Predicate<IHelper> predicate) { this.predicate = predicate; }
                }
            """,
            "example/IHelper.java" to """
                package example;
                public interface IHelper {
                    <T extends net.minecraft.world.entity.Mob & IHelper> T asMob();
                }
            """),
            apiExtra = mapOf(
                "net/minecraft/world/level/Level.java" to """
                    package net.minecraft.world.level;
                    public class Level {
                        public net.minecraft.world.level.storage.LevelData getLevelData() { return null; }
                        public boolean isThundering() { return false; }
                    }
                """,
                "net/minecraft/world/entity/Entity.java" to """
                    package net.minecraft.world.entity;
                    public class Entity {
                        public net.minecraft.world.level.Level level() { return null; }
                    }
                """,
                "net/minecraft/world/entity/Mob.java" to """
                    package net.minecraft.world.entity;
                    public class Mob extends Entity {}
                """
            )
        )
        assertTrue(fixture.rule.plan(fixture.units.first()).isEmpty())
        assertTrue(fixture.rule.generated().isEmpty())
        assertTrue(fixture.mixins.registered(fixture.root).isEmpty())
    }

    @Test fun `sunflower calls keep receiver nodes and left to right argument order`() {
        val fixture = fixture("sunflower", mapOf("example/SunflowerPot.java" to """
            package example;
            class SunflowerPot {
                boolean rain(net.minecraft.world.level.Level level) {
                    return level.getLevelData().isRaining();
                }
                boolean thunder(net.minecraft.world.level.Level level) {
                    return level.getLevelData().isThundering();
                }
                void clear(net.minecraft.world.level.Level level) {
                    level.getLevelData().setRaining(value());
                }
                boolean value() { return false; }
            }
        """))
        val unit = fixture.units.single()
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in fixture.rule.names() }
        val receivers = java.util.IdentityHashMap<MethodCallExpr, com.github.javaparser.ast.expr.Expression>()
        calls.forEach { receivers[it] = it.scope.orElseThrow() }
        val before = LexicalPreservingPrinter.print(unit)
        val plan = fixture.rule.plan(unit)
        assertEquals(3, plan.size)
        assertEquals(before, LexicalPreservingPrinter.print(unit))
        plan.forEach { it() }
        calls.forEach { call ->
            assertEquals("com.modporter.generated.example.v2612.weather.LegacyWeatherData", call.scope.orElseThrow().toString())
            assertSame(receivers.getValue(call), call.getArgument(0))
        }
        assertEquals(listOf("level.getLevelData()", "value()"), calls.single { it.nameAsString == "setRaining" }.arguments.map { it.toString() })
        val printed = LexicalPreservingPrinter.print(unit)
        assertContains(printed, "LegacyWeatherData.isRaining(level.getLevelData())")
        assertContains(printed, "LegacyWeatherData.isThundering(level.getLevelData())")
        assertContains(printed, "LegacyWeatherData.setRaining(level.getLevelData(), value())")
    }

    @Test fun `generated helper uses exact weak identity dispatch and source pinned mixins`() {
        val fixture = fixture("generated", mapOf("example/Use.java" to """
            package example;
            class Use {
                boolean run(net.minecraft.world.level.storage.LevelData data) { return data.isRaining(); }
            }
        """))
        fixture.rule.plan(fixture.units.single()).forEach { it() }
        val generated = fixture.rule.generated()
        assertEquals(2, generated.size)
        val helper = generated.values.single { "final class LegacyWeatherData" in it }
        val access = generated.values.single { "interface LegacyDerivedWeatherDataAccess" in it }
        assertContains(access, "ServerLevelData modporter\$legacyWeatherWrapped()")
        assertContains(helper, "ReferenceQueue<LevelData>")
        assertContains(helper, "System.identityHashCode(referent)")
        assertContains(helper, "mine == reference.get()")
        assertContains(helper, "data.getClass() == PrimaryLevelData.class")
        assertContains(helper, "data.getClass() == DerivedLevelData.class")
        assertContains(helper, "ClientLevel\$ClientLevelData")
        assertFalse("import net.minecraft.client" in helper)
        assertFalse("setRainLevel" in helper)
        assertFalse("WeakHashMap" in helper)

        val mixins = fixture.mixins.registered(fixture.root).associateBy { it.name }
        assertEquals(setOf("LegacyDerivedWeatherDataMixin", "LegacyWeatherPacketMixin"), mixins.keys)
        val derived = mixins.getValue("LegacyDerivedWeatherDataMixin")
        assertEquals("net.minecraft.world.level.storage.DerivedLevelData", derived.target)
        assertEquals("net/minecraft/world/level/storage/DerivedLevelData.java", derived.targetSource)
        assertEquals("245acb3cdd7fc682770408ef60ffa663fff9865981dc0027023e488ef912cdc8", derived.targetSourceSha256)
        assertEquals(Neo2612GeneratedMixins.Side.COMMON, derived.side)
        val packet = mixins.getValue("LegacyWeatherPacketMixin")
        assertEquals("net.minecraft.client.multiplayer.ClientPacketListener", packet.target)
        assertEquals("net/minecraft/client/multiplayer/ClientPacketListener.java", packet.targetSource)
        assertEquals("eeb6e949ed4a7e39c116d779469d2414b0877d49140cc048d5f62c9dbd802008", packet.targetSourceSha256)
        assertEquals(Neo2612GeneratedMixins.Side.CLIENT, packet.side)
        assertEquals(1, Regex("ordinal = 0").findAll(packet.source).count())
        assertEquals(1, Regex("ordinal = 1").findAll(packet.source).count())
        assertFalse("ordinal = 2" in packet.source)
        assertTrue(packet.source.indexOf("packetRaining(level.getLevelData(), true)") < packet.source.indexOf("original.call(level, value)"))
        val stop = packet.source.substringAfter("modporter\$legacyStopRaining")
        assertTrue(stop.indexOf("packetRaining(level.getLevelData(), false)") < stop.indexOf("original.call(level, value)"))
    }

    @Test fun `contract pins old fields target thresholds and packet ordinals`() {
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/weather-data-contract.json"))
            .bufferedReader().use { it.readText() }
        for (hash in listOf(
            "ef746c8845bfb20a123e4d148d71662f34879f181cdf16ede6011f08ae333704",
            "69ed79eb94c5f4466040d65dec44cfab8106fa977ee9a98db991ad5560a01ee6",
            "8cf8f7f3cb92c5bc26956e0ed83c1d5589f5a4ca8caa66f88af1096a1ab52af7",
            "6f974836cdd88ca2459ef278492e16abf5d84f0218455f73415272e4d48699f0",
            "cdaa9df41f91164a9a150533a3cd8583859def2603036731d03ae0b0490c149d",
            "435aad32b1f45bff78785e9dbd9db60881e97b886981cdb295b6637e6027fa2d",
            "24898ea2e42578785d981239525ac7bc0a6f765c075eae2a1350e32ae58b0cfe"
        )) assertContains(text, hash)
        assertContains(text, "\"rainThreshold\": 0.2")
        assertContains(text, "\"thunderThreshold\": 0.9")
        assertContains(text, "\"START_RAINING\": 0")
        assertContains(text, "\"STOP_RAINING\": 1")
        assertContains(text, "\"RAIN_LEVEL_CHANGE\": 2")
    }

    @Test fun `source and linked virtual overrides fail before mutation`() {
        val sourceFailure = assertFailsWith<IllegalArgumentException> {
            fixture("source-override", mapOf("example/CustomData.java" to """
                package example;
                abstract class CustomData implements net.minecraft.world.level.storage.LevelData {
                    @Override public boolean isRaining() { return true; }
                }
                class Use { boolean run(net.minecraft.world.level.storage.LevelData data) { return data.isRaining(); } }
            """))
        }
        assertContains(sourceFailure.message.orEmpty(), "removed virtual weather override")

        val linkedFailure = assertFailsWith<IllegalArgumentException> {
            fixture(
                "linked-override",
                mapOf("example/Use.java" to """
                    package example;
                    class Use { boolean run(external.CustomData data) { return data.isThundering(); } }
                """),
                mapOf("external/CustomData.java" to """
                    package external;
                    public class CustomData implements net.minecraft.world.level.storage.LevelData {
                        public boolean isRaining() { return false; }
                        public boolean isThundering() { return true; }
                        public void setRaining(boolean value) {}
                    }
                """)
            )
        }
        assertContains(linkedFailure.message.orEmpty(), "Linked LevelData weather override")
    }

    @Test fun `method references implicit calls and super dispatch fail closed`() {
        assertFailsWith<IllegalArgumentException> {
            fixture("reference", mapOf("example/Reference.java" to """
                package example;
                class Reference {
                    java.util.function.Predicate<net.minecraft.world.level.storage.LevelData> p =
                        net.minecraft.world.level.storage.LevelData::isRaining;
                }
            """))
        }
        assertFailsWith<IllegalArgumentException> {
            fixture("implicit", mapOf("example/Implicit.java" to """
                package example;
                abstract class Implicit implements net.minecraft.world.level.storage.LevelData {
                    boolean run() { return isRaining(); }
                }
            """))
        }
        assertFailsWith<IllegalArgumentException> {
            fixture(
                "super",
                mapOf("example/SuperUse.java" to """
                    package example;
                    class SuperUse extends external.BaseData { boolean run() { return super.isRaining(); } }
                """),
                mapOf("external/BaseData.java" to """
                    package external;
                    public class BaseData implements net.minecraft.world.level.storage.LevelData {
                        public boolean isRaining() { return false; }
                        public boolean isThundering() { return false; }
                        public void setRaining(boolean value) {}
                    }
                """)
            )
        }
    }

    @Test fun `unrelated same names stay untouched and owner is required only for a real call`() {
        val unrelated = fixture("unrelated", mapOf("example/Other.java" to """
            package example;
            class Other {
                boolean isRaining() { return true; }
                boolean run() { return isRaining(); }
            }
        """), modId = false)
        val before = LexicalPreservingPrinter.print(unrelated.units.single())
        assertTrue(unrelated.rule.plan(unrelated.units.single()).isEmpty())
        assertEquals(before, LexicalPreservingPrinter.print(unrelated.units.single()))
        assertTrue(unrelated.rule.generated().isEmpty())
        assertTrue(unrelated.rule.notes().isEmpty())
        assertTrue(unrelated.mixins.registered(unrelated.root).isEmpty())

        assertFailsWith<IllegalArgumentException> {
            fixture("ownerless", mapOf("example/Use.java" to """
                package example;
                class Use { boolean run(net.minecraft.world.level.storage.LevelData data) { return data.isRaining(); } }
            """), modId = false)
        }
    }
}
