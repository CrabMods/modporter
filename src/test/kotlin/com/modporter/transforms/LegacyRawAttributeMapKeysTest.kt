package com.modporter.core.transforms.structural

import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyRawAttributeMapKeysTest {
    private val map = "com.google.common.collect.ImmutableMap"
    private val attribute = "net.minecraft.world.entity.ai.attributes.Attribute"
    private val attributes = "net.minecraft.world.entity.ai.attributes.Attributes"
    private fun fixture(expression: String, extra: String = "", type: String = "class Fresh") =
        "package neutral;\nimport $map;\nimport $attribute;\nimport $attributes;\n$extra\n$type { Object get(){ return $expression; } }\n"

    @Test fun unwrapsOnlyOldRawKeySlotsWithTheSameBuilderValueAndOpOrder() {
        val input = fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, read(1)).put(Attributes.MOVEMENT_SPEED, read(2)).put(Attributes.ARMOR.value(), read(3)).build()")
            .replace("Object get", "/* 字 😀 */\tObject get")
        val expected = input.replace("Attributes.ARMOR, read(1)", "Attributes.ARMOR.value(), read(1)")
            .replace("Attributes.MOVEMENT_SPEED, read(2)", "Attributes.MOVEMENT_SPEED.value(), read(2)")
        for (separator in listOf("\n", "\r\n", "\r")) {
            val result = LegacyRawAttributeMapKeys.migrate(input.replace("\n", separator))
            assertEquals(expected.replace("\n", separator), result)
            assertEquals(result, LegacyRawAttributeMapKeys.migrate(result))
        }
        val qualified = fixture("$map.<$attribute, Double>builder().put($attributes.ATTACK_DAMAGE, 1.0).build()")
        assertEquals(qualified.replace("$attributes.ATTACK_DAMAGE,", "$attributes.ATTACK_DAMAGE.value(),"),
            LegacyRawAttributeMapKeys.migrate(qualified))
        val keepComment = fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR /* keep */, 1.0).build()")
        assertEquals(keepComment.replace("Attributes.ARMOR /* keep */", "Attributes.ARMOR.value() /* keep */"),
            LegacyRawAttributeMapKeys.migrate(keepComment))
    }

    @Test fun leavesHolderConsumersAndGuessedBindingsUntouched() {
        val cases = listOf(
            fixture("ImmutableMap.<Holder<Attribute>, Double>builder().put(Attributes.ARMOR, 1.0).build()"),
            fixture("ImmutableMap.<Double, Attribute>builder().put(1.0, Attributes.ARMOR).build()"),
            fixture("ImmutableMap.builder().put(Attributes.ARMOR, 1.0).build()"),
            fixture("someBuilder.put(Attributes.ARMOR, 1.0).build()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.FOLLOW_RANGE, 1.0).build()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR.value(), 1.0).build()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes./*comment*/ARMOR, 1.0).build()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(this.Attributes.ARMOR, 1.0).build()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()", "import static external.Names.*;"),
            fixture("ImmutableMap.<Attribute, Double>builder().put($attributes.ARMOR, 1.0).build()", "import external.net;"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()", type = "class Fresh<Attribute>"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()", type = "class Fresh extends Unknown"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()").replace("import $map", "import third.party.ImmutableMap"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()").replace("import $attributes", "import third.party.Attributes"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()").replace("import $attribute;", "import third.party.Attribute;"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()").replace("get()", "get(Fake Attributes)"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()").replace("get()", "get(Fake ImmutableMap)"),
            fixture("AttributeSupplier.builder().add(Attributes.ARMOR, 1.0).build()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Map.entry(Attributes.ARMOR, 1.0)).build()"),
            fixture("\"ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).build()\""),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).buildKeepingLast()"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR, 1.0).build()", type = "class Fresh<net>"),
            fixture("ImmutableMap.<Attribute, Double>builder().put(Attributes.ARMOR, 1.0).size()"),
            fixture("ImmutableMap.<Attribute, Double>builder().putAll(other).put(Attributes.ARMOR, 1.0).build()")
        )
        for (input in cases) assertEquals(input, LegacyRawAttributeMapKeys.migrate(input), input)
    }
}
