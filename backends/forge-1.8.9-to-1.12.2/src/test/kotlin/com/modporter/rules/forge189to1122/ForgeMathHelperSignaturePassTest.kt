package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeMathHelperSignaturePassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeMathHelperSignaturePass()

    @Test
    fun `explicit native owner and widening float or int preserve the original double overload`() {
        val pre = source("sample.pine.terrain", "Slope", body = """
            // MathHelper.floor_double(x) in text, not a call
            String marker = "MathHelper.floor_double(x)";
            int floor(float x) { return MathHelper.floor_double(x); }
            int ceil(int y) { return MathHelper.ceiling_double_int(y); }
            float sqrt(long d) { return MathHelper.sqrt_double(d); }
        """.trimIndent()).replace("\n", "\r\n")
        val path = put(temp, "Slope.java", pre)
        assertEquals(4, rule.analyze(temp).changeCount)
        assertEquals(pre, Files.readString(path))
        val ran = rule.apply(temp)
        assertTrue(ran.errors.isEmpty(), ran.errors.toString())
        assertEquals(4, ran.changeCount)
        val expected = pre.replace("import net.minecraft.util.MathHelper;", "import net.minecraft.util.math.MathHelper;")
            .replace("return MathHelper.floor_double(x);", "return MathHelper.floor((double)(x));")
            .replace("return MathHelper.ceiling_double_int(y);", "return MathHelper.ceil((double)(y));")
            .replace("return MathHelper.sqrt_double(d);", "return MathHelper.sqrt((double)(d));")
        assertEquals(expected, Files.readString(path))
        assertEquals(0, rule.apply(temp).changeCount)
        assertEquals(expected, Files.readString(path))
    }

    @Test
    fun `independent namespace clamps as integers and null resolves Random not String`() {
        val p = put(temp, "Gauge.java", source("unrelated.lantern.ritual", "Gauge", body = """
            int cap(int mana) { return MathHelper.clamp_int(mana, 0, 20); }
            int pick() { return MathHelper.getRandomIntegerInRange(null, 1, 3); }
            float rotation(float yaw) { return MathHelper.cos(yaw); }
        """.trimIndent()))
        assertEquals(3, rule.apply(temp).changeCount)
        val text = Files.readString(p)
        assertTrue("MathHelper.clamp((int)(mana), 0, 20)" in text)
        assertTrue("MathHelper.getInt((java.util.Random)(null), 1, 3)" in text)
        assertTrue("MathHelper.cos(yaw)" in text)
    }

    @Test
    fun `custom opt outs and unresolved shapes are never partially migrated`() {
        val examples = listOf(
            source("alien.vendor", "WrongPrimitive", body = "int f(){return MathHelper.clamp_int(1.0D,0,9);}"),
            source("alien.vendor", "NullPrimitive", body = "int f(){return MathHelper.floor_double(null);}"),
            source("alien.vendor", "Custom", owner = "import vendor.math.MathHelper;",
                body = "int f(double x) { return MathHelper.floor_double(x); }"),
            source("alien.vendor", "Wildcard", owner = "import net.minecraft.util.*;",
                body = "int f(double x) { return MathHelper.floor_double(x); }"),
            source("alien.vendor", "Mixed",
                body = "int f(double x) { return MathHelper.floor_double(x) + MathHelper.unknown(x); }"),
            source("alien.vendor", "ArgumentIsPoly",
                body = "int f() { return MathHelper.floor_double(getNum()); } <T> T getNum(){ return null; }"),
            source("alien.vendor", "Shadow",
                body = "int f(vendor.math.MathHelper MathHelper) { return MathHelper.floor_double(1); }"),
            source("alien.vendor", "MethodReference",
                body = "java.util.function.DoubleToIntFunction r = MathHelper::floor_double;"),
            source("alien.vendor", "UnknownAncestor", parent = "extends Missing",
                body = "int f(double x) { return MathHelper.floor_double(x); }"),
            source("alien.vendor", "WrongArity",
                body = "int f(double x) { return MathHelper.floor_double(x, x); }"),
            source("alien.vendor", "StaticShadow", owner = "import net.minecraft.util.MathHelper;\nimport static vendor.Some.*;",
                body = "int f(double x) { return MathHelper.floor_double(x); }")
        )
        examples.forEachIndexed { i, pre ->
            val place = temp.resolve("case$i")
            val file = put(place, "Example.java", pre)
            assertEquals(0, rule.apply(place).changeCount, pre)
            assertEquals(pre, Files.readString(file))
        }
    }

    @Test
    fun `local hierarchy can be identified but a competing inherited field blocks the unit`() {
        val pre = source("neutral.shapes", "Leaf", parent = "extends Branch",
            body = "int f(double x) { return MathHelper.floor_double(x); }")
        val branch = put(temp, "Branch.java", "package neutral.shapes; class Branch {}")
        val leaf = put(temp, "Leaf.java", pre)
        assertEquals(2, rule.analyze(temp).changeCount)
        Files.writeString(branch, "package neutral.shapes; class Branch { vendor.Helper MathHelper; }")
        assertEquals(0, rule.apply(temp).changeCount)
        assertEquals(pre, Files.readString(leaf))
    }

    private fun put(dir: Path, name: String, text: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), text)
    }

    private fun source(pkg: String, name: String, owner: String = "import net.minecraft.util.MathHelper;",
                       parent: String = "", body: String): String = """
        package $pkg;
        $owner
        class $name $parent {
            $body
        }
    """.trimIndent()
}
