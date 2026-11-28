package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612NotifySounds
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

class Neo2612NotifySoundsTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(val root: Path, val units: List<CompilationUnit>, val rule: Neo2612NotifySounds)

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also { file ->
        file.parent.createDirectories()
        file.writeText(text.trimIndent())
    }

    private fun fixture(name: String, sources: Map<String, String>, apiExtra: Map<String, String> = emptyMap(), modId: Boolean = true): Fixture {
        val root = temp.resolve(name).createDirectories()
        if (modId) put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        val apiSources = linkedMapOf(
            "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
            "net/minecraft/sounds/SoundSource.java" to "package net.minecraft.sounds; public enum SoundSource { PLAYERS }",
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                public class Player {
                    public void playNotifySound(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch) {}
                }
            """,
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer extends net.minecraft.world.entity.player.Player {
                    @Override public void playNotifySound(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch) {}
                }
            """,
            "net/minecraft/client/player/LocalPlayer.java" to """
                package net.minecraft.client.player;
                public class LocalPlayer extends net.minecraft.world.entity.player.Player {
                    @Override public void playNotifySound(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch) {}
                }
            """,
            "net/neoforged/neoforge/common/util/FakePlayer.java" to """
                package net.neoforged.neoforge.common.util;
                public class FakePlayer extends net.minecraft.server.level.ServerPlayer {}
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
        return Fixture(root, units, Neo2612NotifySounds(root, units, solver))
    }

    @Test fun `vanilla family calls retain receiver and argument nodes and generate isolated client bridge`() {
        val fixture = fixture("family", mapOf("example/Calls.java" to """
            package example;
            import net.minecraft.sounds.*;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.client.player.LocalPlayer;
            import net.neoforged.neoforge.common.util.FakePlayer;
            class Calls {
                void call(Player player, ServerPlayer server, LocalPlayer local, FakePlayer fake,
                          SoundEvent sound, SoundSource source, float volume, float pitch) {
                    player.playNotifySound(sound, source, volume, pitch);
                    server.playNotifySound(sound, source, volume, pitch);
                    local.playNotifySound(sound, source, volume, pitch);
                    fake.playNotifySound(sound, source, volume, pitch);
                }
            }
            class Child extends Player {
                void implicit(SoundEvent sound, SoundSource source, float volume, float pitch) {
                    playNotifySound(sound, source, volume, pitch);
                }
            }
        """))
        val unit = fixture.units.single()
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "playNotifySound" }
        val receivers = calls.map { call -> call.scope.orElse(null) }
        val arguments = calls.map { call -> call.arguments.toList() }

        assertEquals(setOf("playNotifySound"), fixture.rule.names())
        fixture.rule.plan(unit).forEach { action -> action() }

        calls.forEachIndexed { index, call ->
            assertEquals("com.modporter.generated.example.v2612.sounds.LegacyNotifySounds", call.scope.orElseThrow().toString())
            val receiver = receivers[index]
            if (receiver != null) assertSame(receiver, call.arguments[0]) else assertTrue(call.arguments[0] is ThisExpr)
            arguments[index].forEachIndexed { argumentIndex, argument ->
                assertSame(argument, call.arguments[argumentIndex + 1])
            }
        }
        val printed = LexicalPreservingPrinter.print(unit)
        val reparsed = JavaParser().parse(printed).result.orElseThrow()
        assertEquals(unit, reparsed, printed)

        val generated = fixture.rule.generated()
        assertEquals(2, generated.size)
        val common = generated.entries.single { it.key.fileName.toString() == "LegacyNotifySounds.java" }.value
        val client = generated.entries.single { it.key.fileName.toString() == "LegacyNotifySoundsClient.java" }.value
        assertContains(common, "serverPlayer.connection.send(new ClientboundSoundPacket")
        assertContains(common, "Class.forName(CLIENT_BRIDGE")
        assertContains(common, "\"net.minecraft.client.player.LocalPlayer\"")
        assertContains(common, "\"net.neoforged.neoforge.common.util.FakePlayer\"")
        assertContains(common, "\"example.Child\"")
        assertContains(common, "Unproved Player subclass has no retained playNotifySound override")
        assertFalse(common.contains("import net.minecraft.client"), common)
        assertFalse(common.contains("LocalPlayer.class"), common)
        assertContains(client, "import net.minecraft.client.player.LocalPlayer;")
        assertContains(client, "playLocalSound(")
        assertEquals(1, fixture.rule.notes().size)

        val second = Neo2612NotifySounds(fixture.root, fixture.units, CombinedTypeSolver())
        assertTrue(fixture.units.flatMap { second.plan(it) }.isEmpty())
    }

    @Test fun `source override super dispatch method reference and linked override fail before edits`() {
        val override = assertFailsWith<IllegalArgumentException> {
            fixture("override", mapOf("example/Override.java" to """
                package example;
                class Override extends net.minecraft.world.entity.player.Player {
                    @java.lang.Override public void playNotifySound(net.minecraft.sounds.SoundEvent sound,
                        net.minecraft.sounds.SoundSource source, float volume, float pitch) {}
                }
            """))
        }
        assertContains(override.message.orEmpty(), "virtual override transport")

        val outerThis = assertFailsWith<IllegalArgumentException> {
            fixture("outer-this", mapOf("example/OuterThis.java" to """
                package example;
                class OuterThis extends net.minecraft.world.entity.player.Player {
                    class Inner {
                        void call(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source) {
                            playNotifySound(sound, source, 1.0F, 1.0F);
                        }
                    }
                }
            """))
        }
        assertContains(outerThis.message.orEmpty(), "enclosing instance rather than the current Player this")

        val superCall = assertFailsWith<IllegalArgumentException> {
            fixture("super", mapOf("example/SuperCall.java" to """
                package example;
                class SuperCall extends net.minecraft.server.level.ServerPlayer {
                    void call(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source) {
                        super.playNotifySound(sound, source, 1.0F, 1.0F);
                    }
                }
            """))
        }
        assertContains(superCall.message.orEmpty(), "super dispatch")

        val reference = assertFailsWith<IllegalArgumentException> {
            fixture("reference", mapOf("example/Reference.java" to """
                package example;
                class Reference {
                    interface Notify { void play(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch); }
                    Notify bind(net.minecraft.world.entity.player.Player player) { return player::playNotifySound; }
                }
            """))
        }
        assertContains(reference.message.orEmpty(), "creation-time")

        val linked = assertFailsWith<IllegalArgumentException> {
            fixture("linked", mapOf("example/LinkedCall.java" to """
                package example;
                class LinkedCall {
                    void call(external.ExternalPlayer player, net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source) {
                        player.playNotifySound(sound, source, 1.0F, 1.0F);
                    }
                }
            """), apiExtra = mapOf("external/ExternalPlayer.java" to """
                package external;
                public class ExternalPlayer extends net.minecraft.world.entity.player.Player {
                    @Override public void playNotifySound(net.minecraft.sounds.SoundEvent sound,
                        net.minecraft.sounds.SoundSource source, float volume, float pitch) {}
                }
            """))
        }
        assertContains(linked.message.orEmpty(), "source-bound virtual transport")

        val inheritedExternal = assertFailsWith<IllegalArgumentException> {
            fixture("linked-inherited", mapOf("example/LinkedInherited.java" to """
                package example;
                class LinkedInherited {
                    void call(external.InheritedPlayer player, net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source) {
                        player.playNotifySound(sound, source, 1.0F, 1.0F);
                    }
                }
            """), apiExtra = mapOf("external/InheritedPlayer.java" to """
                package external;
                public class InheritedPlayer extends net.minecraft.world.entity.player.Player {}
            """))
        }
        assertContains(inheritedExternal.message.orEmpty(), "without a source inheritance proof")
    }

    @Test fun `unrelated calls neither need an owner nor emit support`() {
        val fixture = fixture("unrelated", mapOf("example/Other.java" to """
            package example;
            class Other {
                void playNotifySound(Object a, Object b, float c, float d) {}
                void call() { playNotifySound(null, null, 1.0F, 1.0F); }
            }
        """), modId = false)
        assertTrue(fixture.units.flatMap { fixture.rule.plan(it) }.isEmpty())
        assertTrue(fixture.rule.generated().isEmpty())
        assertTrue(fixture.rule.notes().isEmpty())
    }

    @Test fun `source proof records the audited dispatch and target boundaries`() {
        val text = requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/notify-sound-contract.json"
        )).bufferedReader().use { it.readText() }
        assertContains(text, "6cc29c40ef70b4cb7878456117548a156cbbbc4a51d30aaa351983f4ffc1dc5c")
        assertContains(text, "844e9db374d792e6a832204419f25c92040a32ad62aa0b979b6c5568ea605955")
        assertContains(text, "FakePlayer\": \"still extends ServerPlayer without an override")
        assertContains(text, "common helper has no symbolic LocalPlayer reference")
        assertContains(text, "runtime subtype outside the vanilla/source allowlist")
        assertContains(text, "Entity.random field")
    }
}