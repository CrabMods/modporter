package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ScreenCommandsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192ScreenCommands
    private val screen = """
        package action;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.Component;

        public final class Actions extends Screen {
            public Actions() { super(Component.literal("Jobs")); }
            public void reset() { issue("camp leave"); }
            public void join(String selector) { issue("camp join " + selector); }
            public Runnable queue(Choice entry) { return () -> issue("camp join " + entry.key()); }
            public record Choice(String key) {}
            private void issue(String command) {
                Minecraft client = Minecraft.getInstance();
                if (client.player != null && client.player.connection != null) {
                    client.setScreen(null);
                    client.player.connection.sendCommand(command);
                }
            }
        }
    """.trimIndent()

    private val book = """
        package action;
        import com.mojang.brigadier.CommandDispatcher;
        import com.mojang.brigadier.arguments.StringArgumentType;
        import net.minecraft.commands.Commands;
        import net.minecraft.commands.CommandSourceStack;
        public final class CommandsBook {
            public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
                dispatcher.register(Commands.literal("camp")
                    .then(Commands.literal("leave").executes(ctx -> 1))
                    .then(Commands.literal("join").then(
                        Commands.argument("id", StringArgumentType.string()).executes(ctx -> 2))));
            }
        }
    """.trimIndent()

    private val event = """
        package events;
        import action.CommandsBook;
        import net.minecraftforge.event.RegisterCommandsEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        @Mod.EventBusSubscriber(modid = "foresttools")
        public final class Registration {
            @SubscribeEvent
            public static void onRegister(RegisterCommandsEvent event) {
                CommandsBook.register(event.getDispatcher());
            }
        }
    """.trimIndent()

    private val entry = """
        package action;
        import net.minecraftforge.fml.common.Mod;
        @Mod("foresttools")
        public final class Entry {}
    """.trimIndent()

    private fun put(path: String, text: String) = dir.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text)
    }
    private fun project(
        input: String = screen, commands: String = book, register: String = event, mod: String = entry,
    ) = listOf(
        put("src/main/java/action/Actions.java", input),
        put("src/main/java/action/CommandsBook.java", commands),
        put("src/main/java/events/Registration.java", register),
        put("src/main/java/action/Entry.java", mod),
    )

    private fun reject(files: List<Path>, name: String) {
        val before = files.map { it.readText() }
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount, name)
        assertEquals("forge1192-screen-command-signed", dry.refusals.single().ruleId, name)
        assertEquals(dry, pass.apply(dir), name)
        assertEquals(before, files.map { it.readText() }, name)
    }

    @Test fun closeRereadAndNullablePreviewAtTheSignedEntryArePreserved() {
        val text = screen.replace("    ", "\t").replace("\n", "\r\n")
        val files = project(text)
        val before = files.map { it.readText() }
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(before, files.map { it.readText() })
        assertEquals(dry, pass.apply(dir))
        val expected = text.replace("connection.sendCommand(command)", "commandSigned(command, null)")
        assertEquals(listOf(expected) + before.drop(1), files.map { it.readText() })
        assertEquals(0, pass.apply(dir).changeCount)
    }

    @Test fun privateEntryDoesNotProveThatItsInputsArePresets() {
        for ((from, to) in listOf(
            "public void reset" to "public Object handle() { return this::issue; } public void reset",
            "private void issue" to "public void issue",
            "private void issue" to "private static void issue",
            "issue(\"camp leave\")" to "issue(\"/camp leave\")",
            "issue(\"camp leave\")" to "issue(\"camp stop\")",
            "\"camp join \" + selector" to "selector",
            "entry.key()" to "lookup(entry)",
            "client.setScreen(null);" to "client.setScreen(other);",
            "client.setScreen(null);" to "client.setScreen(null); observe(client);",
            "client.player != null &&" to "client.player != null ||",
            "client.player.connection != null" to "isOnline()",
            "sendCommand(command)" to "sendCommand(command.trim())",
            "sendCommand(command)" to "sendCommand(/* audit */command)",
            "import net.minecraft.client.Minecraft;" to "import local.Minecraft;",
            "private void issue" to "private int Minecraft; private void issue",
        )) {
            assertTrue(from in screen)
            reject(project(input = screen.replace(from, to)), to)
        }
    }

    @Test fun verifyThePathIncludingPreviewableArgumentsNotJustTheLiteralRoot() {
        for ((from, to) in listOf(
            "StringArgumentType.string()" to "MessageArgument.message()",
            "StringArgumentType.string()" to "Template.string()",
            "StringArgumentType.string()" to "provider()",
            "StringArgumentType.string()" to "StringArgumentType.string(1)",
            "StringArgumentType.string()" to "StringArgumentType.string() /* comment */ .value()",
            "Commands.literal(\"camp\")" to "Commands.literal(ROOT)",
            "Commands.literal(\"camp\")" to "Commands.literal(\"camp\").redirect(other)",
            "Commands.literal(\"join\")" to "Commands.literal(\"send\")",
            "Commands.literal(\"leave\")" to "Commands.literal(\"join\")",
            "Commands.literal(\"leave\")" to "Commands.argument(\"any\",MessageArgument.message())",
            ".executes(ctx -> 1)" to "",
            ".executes(ctx -> 2)" to ".then(Commands.literal(\"next\")).executes(ctx -> 2)",
            "CommandDispatcher<CommandSourceStack>" to "CommandDispatcher<Object>",
            "import net.minecraft.commands.Commands;" to "import vendor.Commands;",
        )) {
            assertTrue(from in book)
            reject(project(commands = book.replace(from, to)), to)
        }
        val other = "public static void add(CommandDispatcher<CommandSourceStack> d) {" +
            "String k=\"camp\"; d.register(Commands.literal(k)); }"
        reject(project(commands = book.dropLast(1) + other + "}"), "open root")
        for (kind in listOf("word", "string", "greedyString")) {
            project(commands = book.replace(".string()", ".$kind()"))
            assertEquals(1, pass.apply(dir).changeCount)
        }
    }

    @Test fun aDetachedCommandBuilderDoesNotEstablishAnActiveRoute() {
        for ((from, to) in listOf(
            "CommandsBook.register(event.getDispatcher());" to "",
            "CommandsBook.register" to "Other.register",
            "event.getDispatcher()" to "unrelated.getDispatcher()",
            "event.getDispatcher()" to "event.getDispatcher(false)",
            "CommandsBook.register" to "return; CommandsBook.register",
            "CommandsBook.register" to "if (condition) CommandsBook.register",
            "@SubscribeEvent" to "@Other",
            "public static void" to "public void",
            "RegisterCommandsEvent event" to "RegisterClientCommandsEvent event",
            "modid = \"foresttools\"" to "modid = \"wrong\"",
            "modid = \"foresttools\"" to "modid = \"foresttools\", bus=Mod.EventBusSubscriber.Bus.MOD",
            "net.minecraftforge.event.RegisterCommandsEvent" to "foreign.RegisterCommandsEvent",
            "import action.CommandsBook;" to "import foreign.CommandsBook;",
        )) {
            assertTrue(from in event)
            reject(project(register = event.replace(from, to)), to)
        }
        reject(project(mod = entry.replace("foresttools", "unrelated")), "different entry")
        val from = entry.replace("\"foresttools\"", "Entry.ID")
            .replace("{}", "{ public static final String ID = \"foresttools\"; }")
        val registered = event.replace("\"foresttools\"", "Entry.ID")
            .replace("import action.CommandsBook;", "import action.CommandsBook;\nimport action.Entry;")
        project(register = registered, mod = from)
        assertEquals(1, pass.apply(dir).changeCount)
    }

    @Test fun peerAndSiblingChecksRunBeforeEitherSourceIsChanged() {
        val other = screen.replace("Actions", "Alternate")
        val peer = put("src/main/java/action/Alternate.java", other)
        for (foreign in listOf(
            "package other; class Item extends LocalPlayer {}",
            "package other; class Item extends ClientPacketListener {}",
            "package action; class String {}",
            "package action; class CommandsBook {}",
            "package host; @Mixin(Actions.class) class M {}",
            "package host; @Mixin(targets=\"action.Actions\") class M {}",
            "package host; @Mixin(ClientPacketListener.class) class M {}",
            "package host; class Other { void set(Node node) { node.addChild(get()); } }",
            "package other; class x { Object hidden() { return Commands::literal; } }",
            "package host; class X {",
        )) {
            val aux = put("src/aux/java/foreign/Source.java", foreign)
            reject(project() + listOf(peer, aux), foreign)
        }
        put("src/aux/java/foreign/Source.java", "package action; @Mixin(Chunk.class) class M {}")
        project()
        assertEquals(2, pass.apply(dir).changeCount)
    }
}
