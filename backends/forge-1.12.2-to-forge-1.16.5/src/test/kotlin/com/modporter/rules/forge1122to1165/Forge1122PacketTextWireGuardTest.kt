package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PacketTextWireGuardTest {
    @TempDir lateinit var project: Path
    @Test fun keepsBothNativeOperationsAndTrailingFieldButDoesNotHoldUnrelatedOwners() {
        val source = project.resolve("src/main/java/Carrier.java")
        Files.createDirectories(source.parent)
        val valid = """
            import net.minecraft.network.PacketBuffer;
            import net.minecraft.util.text.ITextComponent;
            import java.io.IOException;
            import io.netty.buffer.ByteBuf;
            class Carrier {
                int id;
                ITextComponent message;
                void load(ByteBuf input) throws IOException {
                    message = ((new PacketBuffer(input))).readTextComponent();
                    id = input.readInt();
                }
                void send(ByteBuf output) {
                    new net.minecraft.network.PacketBuffer(output).writeTextComponent(message);
                    output.writeInt(id);
                }
            }
        """.trimIndent()
        val scope = Forge1122PacketTextWireGuard()
        Files.writeString(source,valid)
        assertEquals(2,scope.analyze(project).refusals.size)
        val held = scope.apply(project)
        assertEquals(2,held.refusals.size)
        assertTrue(held.changes.isEmpty())
        assertEquals(valid,Files.readString(source))
        for (unrelated in listOf(
            "class Local { static class PacketBuffer{ PacketBuffer(Object in){} String readTextComponent(){return \"x\";} } String x(Object o){return new PacketBuffer(o).readTextComponent();} }",
            "import net.minecraft.network.PacketBuffer; class Local { int x(io.netty.buffer.ByteBuf b){return new PacketBuffer(b).readInt();} }",
            "import net.minecraft.network.PacketBuffer; class Local { Object x(io.netty.buffer.ByteBuf b){return (new PacketBuffer(b){public String readTextComponent(int x){ return \"custom\"; }}).readTextComponent(1);} }"
        )) {
            Files.writeString(source,unrelated)
            assertTrue(scope.apply(project).refusals.isEmpty())
            assertEquals(unrelated,Files.readString(source))
        }
    }
}
