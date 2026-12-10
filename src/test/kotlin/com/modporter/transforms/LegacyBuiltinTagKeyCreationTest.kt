package com.modporter.core.transforms.structural

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

internal object LegacyBuiltinTagKeyCreationExamples {
    private const val old = "net.minecraftforge.registries.ForgeRegistries"
    private const val current = "net.minecraft.core.registries.BuiltInRegistries"
    val source = """ 
        package alias.casecheck;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraft.core.registries.BuiltInRegistries;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.tags.TagKey;
        import java.util.function.Predicate;
        class Fresh implements Predicate<String> {
            Object a(ResourceLocation loc) {
                Object a = ForgeRegistries.ITEMS.tags().createTagKey(loc);
                Object b = BuiltInRegistries.BLOCK.tags().createTagKey(compute(/* keep */ loc));
                Object c = net.minecraftforge.registries.ForgeRegistries.BLOCKS.tags().createTagKey(ResourceLocation.parse("a:path/x"));
                Object d = BuiltInRegistries.ITEM.tags().createTagKey(null);
                Object e = ForgeRegistries.ITEMS.tags().getReverseTag(x);
                Object f = TagKey.create(anyKey, loc);
                return b; // outside
            }
            @Override public boolean test(String s) { return false; }
        }
    """.trimIndent()
    val expected = source
        .replace("ForgeRegistries.ITEMS.tags().createTagKey(loc)", tag("ITEM","loc"))
        .replace("BuiltInRegistries.BLOCK.tags().createTagKey(compute(/* keep */ loc))", tag("BLOCK","compute(/* keep */ loc)"))
        .replace("net.minecraftforge.registries.ForgeRegistries.BLOCKS.tags().createTagKey(ResourceLocation.parse(\"a:path/x\"))",
            tag("BLOCK","ResourceLocation.parse(\"a:path/x\")"))
        .replace("BuiltInRegistries.ITEM.tags().createTagKey(null)",tag("ITEM","null"))

    fun tag(domain: String, arg: String) = "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries." +
        domain + ", java.util.Objects.requireNonNull(" + arg + "))"

    private fun sample(expr: String, pre: String = "", header: String = "class Name") =
        "package fixture;\nimport $old;\nimport $current;\n$pre\n$header { Object f() { return $expr; } }\n"

    fun positives() {
        assertEquals(expected,LegacyBuiltinTagKeyCreation.migrate(source))
        assertEquals(expected,LegacyBuiltinTagKeyCreation.migrate(expected))
        assertEquals(expected.replace("\n","\r\n"),LegacyBuiltinTagKeyCreation.migrate(source.replace("\n","\r\n")))
        assertEquals(expected.replace("// outside","// 注释🐚"),LegacyBuiltinTagKeyCreation.migrate(source.replace("// outside","// 注释🐚")))
        assertTrue(expected.contains("compute(/* keep */ loc)"))
        assertTrue(expected.contains("ResourceLocation.parse(\"a:path/x\")"))
        assertTrue(expected.contains("ForgeRegistries.ITEMS.tags().getReverseTag(x)"))
    }

    fun negatives() {
        val modern = sample("TagKey.create(Registries.ITEM,id)")
        val other = "package fixture;\nimport other.ForgeRegistries;\nclass Name { Object f() { return ForgeRegistries.ITEMS.tags().createTagKey(id); } }"
        val cases = listOf(
            modern, other,
            sample("custom.ITEMS.tags().createTagKey(id)"),
            sample("ForgeRegistries.POTIONS.tags().createTagKey(id)"),
            sample("ForgeRegistries.BLOCKS.tags().createTagKey(id, id2)"),
            sample("ForgeRegistries.BLOCKS.tags(a).createTagKey(id)"),
            sample("BuiltInRegistries.BLOCK.tags().<Custom>createTagKey(id)"),
            sample("BuiltInRegistries.BLOCK.tags().createTagKey()"),
            sample("BuiltInRegistries./* keep */BLOCK.tags().createTagKey(id)"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",header = "class Name extends UnknownBase"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",pre="import static other.Owner.*;"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",pre="import possible.shadow.*;"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",pre="import other.net;"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",header="class Name<ForgeRegistries>"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",header="class Name<net>"),
            sample("ForgeRegistries.ITEMS.tags().createTagKey(id)",header="class Name<java>"),
            "package fixture;\nimport $old;\nclass Name { Object f(Fake ForgeRegistries) { return ForgeRegistries.ITEMS.tags().createTagKey(id); } }",
            "package fixture;\nimport $old;\nclass Name { String text=\"ForgeRegistries.ITEMS.tags().createTagKey(id)\"; }"
        )
        for (input in cases) assertEquals(input,LegacyBuiltinTagKeyCreation.migrate(input),input)
    }
}

class LegacyBuiltinTagKeyCreationTest {
    @Test fun provenNativeKeyCreation() = LegacyBuiltinTagKeyCreationExamples.positives()
    @Test fun unprovenOwnersAndCallShapesStayUnchanged() = LegacyBuiltinTagKeyCreationExamples.negatives()
}
