package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals

class ForgeBlockPosSpawnLocalPassTest {
    @TempDir lateinit var dir: Path
    private val head = "package unrelated;\r\nimport net.minecraft.util.BlockPos; // preserved\r\n" +
        "import net.minecraft.world.World;\r\nimport net.minecraft.entity.player.EntityPlayer;\r\n"
    private fun sample(method: String) = head + "class Example { int use(World w, EntityPlayer p) { $method } }\r\n"
    @Test fun nativeBedFallbackCoordinatesImportOnlyAndIdempotent() {
        val text = sample("BlockPos v = p.getBedLocation(0); if ((v) != null) return v.getY()+1; " +
            "v = w.getSpawnPoint(); return v.getX()+v.getZ();")
        val file = Files.writeString(dir.resolve("Example.java"), text)
        val pass = ForgeBlockPosSpawnLocalPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(text, Files.readString(file))
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(text.replace("net.minecraft.util.BlockPos", "net.minecraft.util.math.BlockPos"), Files.readString(file))
        assertEquals(0, pass.apply(dir).changes.size)
    }
    @Test fun identityAndAliasEscapesAreHeld() {
        for (body in listOf("consume(v); return 0;", "return v==other ? 1 : 0;",
            "Object alias = v; return 0;", "Action f = v::getX; return 0;",
            "consume(v = w.getSpawnPoint()); return 0;")) held(sample("BlockPos v = p.getBedLocation(0); $body"))
    }
    @Test fun nonNativeProducerAndForeignOwnerHeld() {
        held(sample("BlockPos v = other.getBedLocation(0); return v.getZ();"))
        held(sample("BlockPos v = p.getBedLocation(); return v.getZ();"))
        held(sample("BlockPos v = p.getBedLocation(0); return v.getZ();")
            .replace("net.minecraft.entity.player.EntityPlayer", "custom.EntityPlayer"))
    }
    @Test fun otherBlockPosTypeUseAndUnknownAssignmentHeld() {
        held(sample("BlockPos v = p.getBedLocation(0); return v.getZ();")
            .replace("class Example {", "class Example { BlockPos retained;"))
        held(sample("BlockPos v = p.getBedLocation(0); v = factory(); return v.getZ();"))
    }
    private fun held(text: String) {
        val file = Files.writeString(dir.resolve("Example.java"), text)
        assertEquals(0, ForgeBlockPosSpawnLocalPass().apply(dir).changes.size)
        assertEquals(text, Files.readString(file))
    }
}
