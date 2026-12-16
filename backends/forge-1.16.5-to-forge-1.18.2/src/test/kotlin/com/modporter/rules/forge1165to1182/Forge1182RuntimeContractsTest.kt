package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Forge1182RuntimeContractsTest {
    @Test
    fun `config callbacks serialize shared map rebuilds without changing unrelated methods`() {
        val root = createTempDirectory("reload-")
        try {
            val src = Files.createDirectories(root.resolve("src/main/java/sample"))
            Files.writeString(src.resolve("Listener.java"), """
                package sample;
                import net.minecraftforge.fml.event.config.ModConfigEvent;
                import sample.Tables;
                public class Listener {
                    public void load(ModConfigEvent event) { Tables.reset(); }
                }
            """.trimIndent())
            val file = src.resolve("Tables.java")
            Files.writeString(file, """
                package sample;
                import java.util.*;
                public class Tables {
                    static final Map<String, String> MAP = new HashMap<>();
                    public static void reset() { MAP.clear(); MAP.computeIfAbsent("key", k -> k); }
                    public static void unrelated() { MAP.clear(); MAP.computeIfAbsent("other", k -> k); }
                }
            """.trimIndent())
            val pass = Forge1182RuntimeContracts()
            assertEquals(1, pass.apply(root).changes.size)
            val result = Files.readString(file)
            assertTrue("static synchronized void reset()" in result, result)
            assertTrue("static void unrelated()" in result, result)
            assertTrue(pass.apply(root).changes.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `command serializers keep constructor specific completions and leave non-string parsers unchanged`() {
        val root = createTempDirectory("commands-")
        try {
            val file = Files.createDirectories(root.resolve("src/main/java/sample")).resolve("Command.java")
            val original = """
                package sample;
                import com.mojang.brigadier.arguments.ArgumentType;
                import com.mojang.brigadier.StringReader;
                import net.minecraft.commands.Commands;
                class Command {
                    private static class Side implements ArgumentType<String> {
                        Side(boolean includeVertical) {}
                        public String parse(StringReader stream) { return stream.readString(); }
                        public Object listSuggestions(Object ctx, Object builder) { return null; }
                    }
                    private static class Strict implements ArgumentType<String> {
                        public String parse(StringReader stream) { return stream.readUnquotedString(); }
                        public Object listSuggestions(Object ctx, Object builder) { return null; }
                    }
                    void start() {
                        Commands.argument("side", new Side(false)).executes(this::run);
                        Commands.argument("key", new Strict());
                    }
                }
            """.trimIndent()
            Files.writeString(file, original)
            val pass = Forge1182RuntimeContracts()
            pass.analyze(root)
            assertEquals(original, Files.readString(file))
            assertTrue(pass.apply(root).errors.isEmpty())
            val migrated = Files.readString(file)
            assertTrue("StringArgumentType.string()).suggests(new Side(false)::listSuggestions).executes" in migrated, migrated)
            assertTrue("""Commands.argument("key", new Strict())""" in migrated)
            assertTrue(pass.apply(root).changes.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `only a matching registered global modifier permits an inferred type`() {
        val root = createTempDirectory("modifiers-")
        try {
            val file = Files.createDirectories(root.resolve("src/main/java/sample")).resolve("Listener.java")
            Files.writeString(file, """
                package sample;
                import net.minecraftforge.common.loot.GlobalLootModifierSerializer;
                class Listener {
                    static final String DOMAIN = "demo";
                    void init(RegistryEvent.Register<GlobalLootModifierSerializer<?>> event) {
                        event.getRegistry().register(new Codec().setRegistryName(new ResourceLocation(Listener.DOMAIN, "test")));
                    }
                }
            """.trimIndent())
            val data = Files.createDirectories(root.resolve("src/main/resources/data"))
            Files.writeString(Files.createDirectories(data.resolve("forge/loot_modifiers")).resolve("global_loot_modifiers.json"),
                """{"entries":["demo:test","demo:unknown"]}""")
            val mods = Files.createDirectories(data.resolve("demo/loot_modifiers"))
            val source = """{"conditions":[{"condition":"minecraft:match_tool","predicate":{"item":"demo:x"}}]}"""
            for (name in listOf("test", "unknown")) Files.writeString(mods.resolve("$name.json"), source)
            val pass = Forge1182RuntimeContracts()
            assertTrue(pass.apply(root).errors.isEmpty())
            val output = Files.readString(mods.resolve("test.json"))
            assertTrue(""""type":"demo:test"""" in output, output)
            assertTrue(""""items":["demo:x"]""" in output, output)
            assertEquals(source, Files.readString(mods.resolve("unknown.json")))
            assertTrue(pass.apply(root).changes.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
