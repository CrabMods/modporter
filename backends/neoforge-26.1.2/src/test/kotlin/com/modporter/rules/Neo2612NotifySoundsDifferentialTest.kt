package com.modporter.rules

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class Neo2612NotifySoundsDifferentialTest {
    @TempDir lateinit var temp: Path

    @Test fun `generated family matches old base server fake local inherited override order null and exception dispatch`() {
        val expected = compileAndRun("source", sources(target = false, includeClient = true), "probe.Driver")
        val target = sources(target = true, includeClient = true).toMutableMap()
        target["generated/LegacyNotifySounds.java"] = commonTemplate()
        target["generated/LegacyNotifySoundsClient.java"] = clientTemplate()
        val actual = compileAndRun("target", target, "probe.Driver")
        assertEquals(expected, actual)
        assertContains(actual, "Player:R,S,C,V,P")
        assertContains(actual, "FakePlayer:R,S,C,V,P,H,X,Y,Z,N,packet:bell:PLAYERS:1.0:2.0:3.0:4.0:5.0:73")
        assertContains(actual, "LocalPlayer:R,S,C,V,P,L,X,Y,Z,local:bell:PLAYERS:1.0:2.0:3.0:4.0:5.0:false")
        assertContains(actual, "OverridePlayer:R,S,C,V,P,override:bell:PLAYERS:4.0:5.0")
    }

    @Test fun `common helper compiles loads and sends on a dedicated server classpath without client classes`() {
        val target = sources(target = true, includeClient = false).toMutableMap()
        target["generated/LegacyNotifySounds.java"] = commonTemplate()
        val output = compileAndRun("server-only", target, "probe.ServerDriver")
        assertContains(output, "R,S,C,V,P,H,X,Y,Z,N,packet:bell:PLAYERS:1.0:2.0:3.0:4.0:5.0:73,send:bell:PLAYERS:1.0:2.0:3.0:4.0:5.0:73")
        assertContains(output, "|guard:A ServerPlayer subclass overrides getRandom")
        assertContains(output, "|unknown:Unproved Player subclass has no retained playNotifySound override: external.UnknownPlayer")
    }

    private fun commonTemplate(): String = assertNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/LegacyNotifySounds.java.template"
    )).bufferedReader().use { it.readText() }
        .replace("@PACKAGE@", "generated")
        .replace("@PLAYER_CLASS@", "net.minecraft.world.entity.player.Player")
        .replace("@SERVER_PLAYER_CLASS@", "net.minecraft.server.level.ServerPlayer")
        .replace("@LOCAL_PLAYER_CLASS@", "net.minecraft.client.player.LocalPlayer")
        .replace("@FAKE_PLAYER_CLASS@", "net.neoforged.neoforge.common.util.FakePlayer")
        .replace("@SOURCE_PLAYER_SUBCLASSES@",
            "\"probe.BaseChild\", \"probe.ServerChild\", \"probe.LocalChild\", \"probe.RandomOverrideServer\"")
        .replace("@CLIENT_CLASS@", "generated.LegacyNotifySoundsClient")

    private fun clientTemplate(): String = assertNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/LegacyNotifySoundsClient.java.template"
    )).bufferedReader().use { it.readText() }.replace("@PACKAGE@", "generated")

    private fun compileAndRun(name: String, sources: Map<String, String>, driver: String): String {
        val root = temp.resolve(name).createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val files = sources.map { (relative, source) ->
            root.resolve("src/$relative").also { file ->
                file.parent.createDirectories()
                file.writeText(source.trimIndent())
            }
        }
        val diagnostics = ByteArrayOutputStream()
        val arguments = listOf("-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(
            null, diagnostics, diagnostics, *arguments.toTypedArray()
        ), diagnostics.toString("UTF-8"))
        return URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            loader.loadClass(driver).getMethod("run").invoke(null) as String
        }
    }

    private fun sources(target: Boolean, includeClient: Boolean): Map<String, String> = buildMap {
        put("probe/Trace.java", """
            package probe;
            public final class Trace {
                private static final java.util.List<String> EVENTS = new java.util.ArrayList<>();
                public static void add(String value) { EVENTS.add(value); }
                public static void clear() { EVENTS.clear(); }
                public static String value() { return String.join(",", EVENTS); }
            }
        """)
        put("net/minecraft/sounds/SoundEvent.java", """
            package net.minecraft.sounds;
            public final class SoundEvent { public final String id; public SoundEvent(String id) { this.id=id; } }
        """)
        put("net/minecraft/sounds/SoundSource.java", "package net.minecraft.sounds; public enum SoundSource { PLAYERS }")
        put("net/minecraft/core/Holder.java", """
            package net.minecraft.core;
            public final class Holder<T> { public final T value; public Holder(T value) { this.value=value; } }
        """)
        put("net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            public final class BuiltInRegistries {
                public static final Registry SOUND_EVENT = new Registry();
                public static final class Registry {
                    public net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> wrapAsHolder(net.minecraft.sounds.SoundEvent sound) {
                        probe.Trace.add("H");
                        return new net.minecraft.core.Holder<>(sound);
                    }
                }
            }
        """)
        put("net/minecraft/util/RandomSource.java", """
            package net.minecraft.util;
            public class RandomSource { public long nextLong() { probe.Trace.add("N"); return 73L; } }
        """)
        put("net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public class Level {
                public void playLocalSound(double x, double y, double z, net.minecraft.sounds.SoundEvent sound,
                    net.minecraft.sounds.SoundSource source, float volume, float pitch, boolean distanceDelay) {}
            }
        """)
        if (includeClient) put("net/minecraft/client/multiplayer/ClientLevel.java", """
            package net.minecraft.client.multiplayer;
            public final class ClientLevel extends net.minecraft.world.level.Level {
                @Override public void playLocalSound(double x, double y, double z, net.minecraft.sounds.SoundEvent sound,
                    net.minecraft.sounds.SoundSource source, float volume, float pitch, boolean distanceDelay) {
                    probe.Trace.add("local:"+sound.id+":"+source+":"+x+":"+y+":"+z+":"+volume+":"+pitch+":"+distanceDelay);
                }
            }
        """)
        put("net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity {
                protected final net.minecraft.util.RandomSource random = new net.minecraft.util.RandomSource();
                private final net.minecraft.world.level.Level level;
                public Entity(net.minecraft.world.level.Level level) { this.level=level; }
                public net.minecraft.world.level.Level level() { probe.Trace.add("L"); return level; }
                public double getX() { probe.Trace.add("X"); return 1.0; }
                public double getY() { probe.Trace.add("Y"); return 2.0; }
                public double getZ() { probe.Trace.add("Z"); return 3.0; }
                public net.minecraft.util.RandomSource getRandom() { return random; }
            }
        """)
        put("net/minecraft/world/entity/player/Player.java", """
            package net.minecraft.world.entity.player;
            public class Player extends net.minecraft.world.entity.Entity {
                public Player(net.minecraft.world.level.Level level) { super(level); }
                ${if (target) "" else "public void playNotifySound(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch) {}"}
            }
        """)
        put("net/minecraft/network/protocol/game/ClientboundSoundPacket.java", """
            package net.minecraft.network.protocol.game;
            public final class ClientboundSoundPacket {
                public final String value;
                public ClientboundSoundPacket(net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                    net.minecraft.sounds.SoundSource source, double x, double y, double z, float volume, float pitch, long seed) {
                    value=sound.value.id+":"+source+":"+x+":"+y+":"+z+":"+volume+":"+pitch+":"+seed;
                    probe.Trace.add("packet:"+value);
                }
            }
        """)
        put("net/minecraft/server/network/ServerGamePacketListenerImpl.java", """
            package net.minecraft.server.network;
            public class ServerGamePacketListenerImpl {
                public void send(net.minecraft.network.protocol.game.ClientboundSoundPacket packet) { probe.Trace.add("send:"+packet.value); }
            }
        """)
        put("net/minecraft/server/level/ServerPlayer.java", """
            package net.minecraft.server.level;
            public class ServerPlayer extends net.minecraft.world.entity.player.Player {
                public final net.minecraft.server.network.ServerGamePacketListenerImpl connection = new net.minecraft.server.network.ServerGamePacketListenerImpl();
                public ServerPlayer(net.minecraft.world.level.Level level) { super(level); }
                ${if (target) "" else """
                    @Override public void playNotifySound(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch) {
                        this.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                            net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source,
                            this.getX(), this.getY(), this.getZ(), volume, pitch, this.random.nextLong()));
                    }
                """}
            }
        """)
        put("net/neoforged/neoforge/common/util/FakePlayer.java", """
            package net.neoforged.neoforge.common.util;
            public final class FakePlayer extends net.minecraft.server.level.ServerPlayer {
                public FakePlayer(net.minecraft.world.level.Level level) { super(level); }
            }
        """)
        if (includeClient) put("net/minecraft/client/player/LocalPlayer.java", """
            package net.minecraft.client.player;
            public class LocalPlayer extends net.minecraft.world.entity.player.Player {
                public LocalPlayer(net.minecraft.world.level.Level level) { super(level); }
                ${if (target) "" else """
                    @Override public void playNotifySound(net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source, float volume, float pitch) {
                        this.level().playLocalSound(this.getX(), this.getY(), this.getZ(), sound, source, volume, pitch, false);
                    }
                """}
            }
        """)
        put("external/UnknownPlayer.java", """
            package external;
            public final class UnknownPlayer extends net.minecraft.world.entity.player.Player {
                public UnknownPlayer(net.minecraft.world.level.Level level){super(level);}
            }
        """)
        put("probe/CustomPlayers.java", """
            package probe;
            class BaseChild extends net.minecraft.world.entity.player.Player { BaseChild(net.minecraft.world.level.Level level){super(level);} }
            class ServerChild extends net.minecraft.server.level.ServerPlayer { ServerChild(net.minecraft.world.level.Level level){super(level);} }
            ${if (includeClient) "class LocalChild extends net.minecraft.client.player.LocalPlayer { LocalChild(net.minecraft.world.level.Level level){super(level);} }" else ""}
            class OverridePlayer extends net.minecraft.world.entity.player.Player {
                OverridePlayer(net.minecraft.world.level.Level level){super(level);}
                ${if (target) "" else "@Override "}public void playNotifySound(net.minecraft.sounds.SoundEvent sound,
                    net.minecraft.sounds.SoundSource source, float volume, float pitch) { Trace.add("override:"+sound.id+":"+source+":"+volume+":"+pitch); }
            }
            class ThrowingPlayer extends net.minecraft.world.entity.player.Player {
                ThrowingPlayer(net.minecraft.world.level.Level level){super(level);}
                ${if (target) "" else "@Override "}public void playNotifySound(net.minecraft.sounds.SoundEvent sound,
                    net.minecraft.sounds.SoundSource source, float volume, float pitch) { Trace.add("throw"); throw new Marker(); }
            }
            class RandomOverrideServer extends net.minecraft.server.level.ServerPlayer {
                RandomOverrideServer(net.minecraft.world.level.Level level){super(level);}
                @Override public net.minecraft.util.RandomSource getRandom(){return super.getRandom();}
            }
            class Marker extends RuntimeException {}
        """)
        val invocation = if (target)
            "generated.LegacyNotifySounds.playNotifySound(receiver(player), sound(), source(), volume(), pitch());"
        else
            "receiver(player).playNotifySound(sound(), source(), volume(), pitch());"
        val directInvocation = if (target)
            "generated.LegacyNotifySounds.playNotifySound(player, sound, source, 4.0F, 5.0F);"
        else
            "player.playNotifySound(sound, source, 4.0F, 5.0F);"
        if (includeClient) put("probe/Driver.java", """
            package probe;
            public final class Driver {
                private static final net.minecraft.sounds.SoundEvent SOUND = new net.minecraft.sounds.SoundEvent("bell");
                private static net.minecraft.world.entity.player.Player receiver(net.minecraft.world.entity.player.Player value){Trace.add("R");return value;}
                private static net.minecraft.sounds.SoundEvent sound(){Trace.add("S");return SOUND;}
                private static net.minecraft.sounds.SoundSource source(){Trace.add("C");return net.minecraft.sounds.SoundSource.PLAYERS;}
                private static float volume(){Trace.add("V");return 4.0F;}
                private static float pitch(){Trace.add("P");return 5.0F;}
                private static void invoke(net.minecraft.world.entity.player.Player player){$invocation}
                private static void invokeDirect(net.minecraft.world.entity.player.Player player, net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source){$directInvocation}
                private static String failure(Runnable action){try{action.run();return "none";}catch(Throwable failure){return failure.getClass().getName();}}
                private static String observe(net.minecraft.world.entity.player.Player player){Trace.clear();invoke(player);return player.getClass().getSimpleName()+":"+Trace.value();}
                public static String run(){
                    net.minecraft.world.level.Level level=new net.minecraft.world.level.Level();
                    net.minecraft.client.multiplayer.ClientLevel client=new net.minecraft.client.multiplayer.ClientLevel();
                    java.util.List<String> result=new java.util.ArrayList<>();
                    result.add(observe(new net.minecraft.world.entity.player.Player(level)));
                    result.add(observe(new BaseChild(level)));
                    result.add(observe(new net.minecraft.server.level.ServerPlayer(level)));
                    result.add(observe(new ServerChild(level)));
                    result.add(observe(new net.neoforged.neoforge.common.util.FakePlayer(level)));
                    result.add(observe(new net.minecraft.client.player.LocalPlayer(client)));
                    result.add(observe(new LocalChild(client)));
                    result.add(observe(new OverridePlayer(level)));
                    result.add("null-base:"+failure(()->invokeDirect(new net.minecraft.world.entity.player.Player(level),null,null)));
                    result.add("null-server:"+failure(()->invokeDirect(new net.minecraft.server.level.ServerPlayer(level),null,net.minecraft.sounds.SoundSource.PLAYERS)));
                    result.add("null-local:"+failure(()->invokeDirect(new net.minecraft.client.player.LocalPlayer(client),null,net.minecraft.sounds.SoundSource.PLAYERS)));
                    Trace.clear();String nullFailure;
                    try{invoke(null);nullFailure="none";}catch(Throwable failure){nullFailure=failure.getClass().getName();}
                    result.add("null:"+Trace.value()+":"+nullFailure);
                    Trace.clear();String throwFailure;
                    try{invoke(new ThrowingPlayer(level));throwFailure="none";}catch(Throwable failure){throwFailure=failure.getClass().getName();}
                    result.add("throwing:"+Trace.value()+":"+throwFailure);
                    return String.join("|",result);
                }
            }
        """) else put("probe/ServerDriver.java", """
            package probe;
            public final class ServerDriver {
                private static final net.minecraft.sounds.SoundEvent SOUND=new net.minecraft.sounds.SoundEvent("bell");
                private static net.minecraft.world.entity.player.Player receiver(net.minecraft.world.entity.player.Player value){Trace.add("R");return value;}
                private static net.minecraft.sounds.SoundEvent sound(){Trace.add("S");return SOUND;}
                private static net.minecraft.sounds.SoundSource source(){Trace.add("C");return net.minecraft.sounds.SoundSource.PLAYERS;}
                private static float volume(){Trace.add("V");return 4.0F;}
                private static float pitch(){Trace.add("P");return 5.0F;}
                public static String run(){
                    Trace.clear();
                    generated.LegacyNotifySounds.playNotifySound(receiver(new net.minecraft.server.level.ServerPlayer(new net.minecraft.world.level.Level())),sound(),source(),volume(),pitch());
                    String sent=Trace.value();
                    Trace.clear();
                    String guard;
                    try {
                        generated.LegacyNotifySounds.playNotifySound(new RandomOverrideServer(new net.minecraft.world.level.Level()),SOUND,
                            net.minecraft.sounds.SoundSource.PLAYERS,4.0F,5.0F);
                        guard="none";
                    } catch(IllegalStateException expected) {
                        guard=expected.getMessage();
                    }
                    String unknown;
                    try {
                        generated.LegacyNotifySounds.playNotifySound(new external.UnknownPlayer(new net.minecraft.world.level.Level()),SOUND,
                            net.minecraft.sounds.SoundSource.PLAYERS,4.0F,5.0F);
                        unknown="none";
                    } catch(IllegalStateException expected) {
                        unknown=expected.getMessage();
                    }
                    return sent+"|guard:"+guard+"|unknown:"+unknown;
                }
            }
        """)
    }
}