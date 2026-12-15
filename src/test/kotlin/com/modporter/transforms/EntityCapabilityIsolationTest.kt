package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyEntityCapability
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.renderEntityCapabilityRegisterMethod
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EntityCapabilityIsolationTest {
    @Test fun `same network id never shares the capability host between server client and replacement`(@TempDir dir: Path) {
        val emitted = StructuralRefactorPass().renderEntityCapabilityRegisterMethod(listOf(
            LegacyEntityCapability("SHIELD", "Shield", "State", "Player", setsEntity = true),
            LegacyEntityCapability("OWNER", "Owner", "Owned", "Entity", setsEntity = false, constructorArgFromEntity = true)
        ))
        assertFalse("WeakHashMap" in emitted)
        // Exercise actual generated Java with Minecraft's numeric ID equality and an
        // attachment store per physical entity. The lookup is the generated event callback.
        val fixture = dir.resolve("Probe.java")
        fixture.writeText("""
            import java.util.*;
            import java.util.function.*;
            public class Probe {
                record AttachmentType<T>(Function<Object,T> init) {
                    static <T> AttachmentType<T> builder(Function<Object,T> make) { return new AttachmentType<>(make); }
                    AttachmentType<T> build() { return this; }
                }
                static class Register {
                    static final Set<String> names = new HashSet<>();
                    <T> Supplier<T> register(String name, Supplier<T> create) {
                        if (!names.add(name)) throw new AssertionError(name);
                        T one = create.get();
                        return () -> one;
                    }
                }
                static class Entity {
                    final Map<Object,Object> values = new IdentityHashMap<>();
                    int id = 17;
                    public int hashCode() { return id; }
                    public boolean equals(Object obj) { return obj instanceof Entity entity && entity.id == id; }
                    <T> T getData(AttachmentType<T> type) {
                        return (T)values.computeIfAbsent(type, ignored -> type.init().apply(this));
                    }
                }
                static class Player extends Entity {}
                interface Shield { void setEntity(Player host); }
                static class State implements Shield {
                    Player host;
                    public void setEntity(Player value) { host = value; }
                }
                interface Owner {}
                record Owned(Entity host) implements Owner {}
                record Key(String path) {
                    Key name() { return this; }
                    String getNamespace() { return "example"; }
                    String getPath() { return path; }
                }
                static final Register ATTACHMENT_TYPES = new Register();
                static final Key SHIELD = new Key("shield"), OWNER = new Key("owner");
                static class EntityType<T> {}
                static class BuiltInRegistries {
                    static final List<EntityType<?>> ENTITY_TYPE = List.of(new EntityType<>());
                }
                static class RegisterCapabilitiesEvent {
                    final Map<Key,BiFunction<Entity,Object,Object>> providers = new HashMap<>();
                    void registerEntity(Key key, EntityType type, BiFunction<Entity,Object,Object> provider) {
                        providers.put(key, provider);
                    }
                }
                $emitted
                public static void verify() {
                    var event = new RegisterCapabilitiesEvent();
                    registerCapabilities(event);
                    var query = event.providers.get(SHIELD);
                    Player server = new Player(), client = new Player(), respawn = new Player();
                    var broken = new WeakHashMap<Entity,State>();
                    broken.put(server, new State());
                    if (!broken.containsKey(client)) throw new AssertionError("Invalid equality control");
                    State a = (State)query.apply(server, null), b = (State)query.apply(client, null);
                    if (a == b || a.host != server || b.host != client) throw new AssertionError("shared capability");
                    if (query.apply(respawn, null) == a || query.apply(new Entity(), null) != null)
                        throw new AssertionError("wrong holder");
                    server.id = 88;
                    if (query.apply(server, null) != a) throw new AssertionError("lost state on numeric id change");
                    if (((Owned)event.providers.get(OWNER).apply(client, null)).host() != client)
                        throw new AssertionError("wrong constructor argument");
                }
            }
        """.trimIndent())
        val errors = ByteArrayOutputStream()
        val code = ToolProvider.getSystemJavaCompiler().run(null, errors, errors, "-proc:none", "-d", dir.toString(), fixture.toString())
        assertEquals(0, code, errors.toString())
        URLClassLoader(arrayOf(dir.toUri().toURL()), null).use { it.loadClass("Probe").getMethod("verify").invoke(null) }
    }
}
