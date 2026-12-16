package com.modporter.rules.forge189to1122

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge189To1122AsmRemapPassTest {
    @Test
    fun `remaps transitive asm subclasses, relative class suffixes, descriptors, field guard, and preserves the original ASM error level`() {
        val dir = createTempDirectory("fg189-asm")
        try {
            val pkg = dir.resolve("src/main/java/com/example/asm")
            Files.createDirectories(pkg)

            Files.writeString(pkg.resolve("BaseTransformer.java"), """
                package com.example.asm;
                import net.minecraft.launchwrapper.IClassTransformer;
                import org.apache.logging.log4j.Level;
                import org.apache.logging.log4j.LogManager;
                import org.apache.logging.log4j.Logger;
                import org.objectweb.asm.ClassWriter;
                public abstract class BaseTransformer implements IClassTransformer {
                    protected final Logger logger = LogManager.getLogger("test");
                    @Override
                    public byte[] transform(String name, String transformedName, byte[] bytes) {
                        logger.log(Level.ERROR, "Patch failed for " + transformedName);
                        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                        return cw.toByteArray();
                    }
                }
            """.trimIndent())

            Files.writeString(pkg.resolve("PacketTransformer.java"), """
                package com.example.asm;
                public class PacketTransformer extends BaseTransformer {
                    public String fullMoved = "net.minecraft.server.management.ItemInWorldManager";
                    public String relDotted = "network.play.client.C09PacketHeldItemChange";
                    public String relSlash = "network/play/server/S09PacketHeldItemChange";
                    public String standaloneDesc = "(Lnet/minecraft/network/play/server/S0CPacketSpawnPlayer;)V";
                }
            """.trimIndent())

            Files.writeString(pkg.resolve("NormalService.java"), """
                package com.example.asm;
                import org.apache.logging.log4j.Level;
                import org.apache.logging.log4j.LogManager;
                import org.apache.logging.log4j.Logger;
                public class NormalService {
                    private final Logger logger = LogManager.getLogger("normal");
                    public void fail() {
                        logger.log(Level.ERROR, "Real runtime error");
                    }
                }
            """.trimIndent())

            val result = Forge189To1122AsmRemapPass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())

            val baseOut = Files.readString(pkg.resolve("BaseTransformer.java"))
            assertFalse("Level.WARN" in baseOut, baseOut)
            assertTrue("Level.ERROR" in baseOut, baseOut)
            assertTrue("ClassWriter.COMPUTE_FRAMES" in baseOut, baseOut)
            assertTrue("__origBytes" in baseOut && "__hasMinecraftField" in baseOut, baseOut)
            assertTrue("ClassReader.SKIP_FRAMES" in baseOut, baseOut)
            assertTrue("public byte[] toByteArray()" in baseOut, baseOut)
            assertFalse("public org.objectweb.asm.MethodVisitor visitMethod(" in baseOut, baseOut)

            val packetOut = Files.readString(pkg.resolve("PacketTransformer.java"))
            assertTrue("\"net.minecraft.server.management.PlayerInteractionManager\"" in packetOut, packetOut)
            assertTrue("\"network.play.client.CPacketHeldItemChange\"" in packetOut, packetOut)
            assertTrue("\"network/play/server/SPacketHeldItemChange\"" in packetOut, packetOut)
            assertTrue("\"(Lnet/minecraft/network/play/server/SPacketSpawnPlayer;)V\"" in packetOut, packetOut)

            val normalOut = Files.readString(pkg.resolve("NormalService.java"))
            assertTrue("Level.ERROR" in normalOut, normalOut)
            assertFalse("Level.WARN" in normalOut, normalOut)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
