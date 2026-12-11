package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedToolMaterialDamagePassTest {
    @TempDir lateinit var temp: Path

    @Test fun rewritesOnlyTheDirectGetterAndRetainsReceiverEvaluation() {
        val pass = profile()
        val source = """
            import net.minecraft.item.Item.ToolMaterial;
            final class Host {
                ToolMaterial once() { return null; }
                float read(ToolMaterial m) { return 4 + m.getDamageVsEntity(); }
                float readOnce() { return once().getDamageVsEntity(); }
            }
        """.trimIndent()
        val file = put("Host", source)
        assertEquals(2, pass.analyze(temp).acceptedMatches.size)
        assertEquals(source, Files.readString(file))
        assertEquals(2, pass.apply(temp).acceptedMatches.size)
        assertEquals(source.replace("getDamageVsEntity", "getAttackDamage"), Files.readString(file))
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test fun refusesNativeMethodReferenceButDoesNotTouchAnAuthorName() {
        val pass = profile()
        val foreign = "final class Author { float getDamageVsEntity(){return 7;} float read(){return getDamageVsEntity();} }"
        val local = put("Author", foreign)
        assertEquals(0, pass.apply(temp).changeCount)
        val reference = """
            import net.minecraft.item.Item.ToolMaterial;
            final class Host { java.util.function.Function<ToolMaterial,Float> run() { return ToolMaterial::getDamageVsEntity; } }
        """.trimIndent()
        val host = put("Host", reference)
        val result = pass.apply(temp)
        assertTrue(result.refusals.any { "method reference" in it.reason }, result.toString())
        assertEquals(0, result.changeCount)
        assertEquals(reference, Files.readString(host))
        assertEquals(foreign, Files.readString(local))
    }

    @Test fun refusesAnUnmigratedMaterialConstantAndMultipleEditedUnits() {
        val pass = profile()
        val source = "import net.minecraft.item.Item.ToolMaterial; final class Host { float read(){return ToolMaterial.EMERALD.getDamageVsEntity();} }"
        val host = put("Host", source)
        val unresolved = pass.apply(temp)
        assertTrue(unresolved.errors.isNotEmpty(), unresolved.toString())
        assertEquals(0, unresolved.changeCount)
        assertEquals(source, Files.readString(host))
        val bounded = source.replace("ToolMaterial.EMERALD", "ToolMaterial.IRON")
        put("Host", bounded)
        val other = bounded.replace("class Host", "class Other")
        val second = put("Other", other)
        val refused = pass.apply(temp)
        assertTrue(refused.errors.any { "at most one guarded Java unit" in it }, refused.toString())
        assertEquals(bounded, Files.readString(host))
        assertEquals(other, Files.readString(second))
    }

    private fun put(name: String, source: String) = temp.resolve("src/main/java/$name.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, source)
    }

    private fun profile(): ForgeTypedToolMaterialDamagePass {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "the exact Forge compilers are required")
        val selector = temp.resolve("profile")
        Files.writeString(selector, "${ForgeTypedToolMaterialDamagePass.profile}\n$old\n$target\n")
        return ForgeTypedToolMaterialDamagePass(selector)
    }
}
