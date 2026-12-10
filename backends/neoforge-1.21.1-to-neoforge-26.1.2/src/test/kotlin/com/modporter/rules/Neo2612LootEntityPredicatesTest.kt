// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612LootEntityPredicates
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Neo2612LootEntityPredicatesTest {
    @Test fun `match tool keeps enchantment level and other item constraints`() {
        val source = Json.parseToJsonElement("""{
          "condition":"match_tool","predicate":{"items":["minecraft:diamond_pickaxe"],
            "enchantments":[{"enchantment":"minecraft:silk_touch","levels":{"min":2}}]}
        }""")
        val expected = Json.parseToJsonElement("""{
          "condition":"match_tool","predicate":{"items":["minecraft:diamond_pickaxe"],
            "predicates":{"minecraft:enchantments":[{"enchantments":"minecraft:silk_touch","levels":{"min":2}}]}}
        }""")
        assertEquals(expected, Neo2612LootEntityPredicates.migrate(source, "loot_table/tool.json"))
        assertEquals(expected, Neo2612LootEntityPredicates.migrate(expected, "loot_table/tool.json"))
    }

    @Test fun `frog variant transport retains the other constraints and is idempotent`() {
        val source = Json.parseToJsonElement("""{
          "condition":"minecraft:damage_source_properties",
          "predicate":{"is_direct":false,"source_entity":{
            "type":"minecraft:frog","type_specific":{"type":"frog","variant":"cold"},
            "components":{"minecraft:custom_name":"Named"}
          }}
        }""")
        val expected = Json.parseToJsonElement("""{
          "condition":"minecraft:damage_source_properties",
          "predicate":{"is_direct":false,"source_entity":{
            "type":"minecraft:frog","components":{"minecraft:custom_name":"Named","minecraft:frog/variant":"minecraft:cold"}
          }}
        }""")
        val target = Neo2612LootEntityPredicates.migrate(source, "loot_table/probe.json")
        assertEquals(expected, target)
        assertEquals(expected, Neo2612LootEntityPredicates.migrate(target, "loot_table/probe.json"))
    }

    @Test fun `an existing contradictory exact variant refuses`() {
        val source = Json.parseToJsonElement("""{
          "condition":"minecraft:damage_source_properties",
          "predicate":{"direct_entity":{
            "type":"frog","type_specific":{"type":"frog","variant":"cold"},"components":{"frog/variant":"warm"}
          }}
        }""")
        assertFailsWith<IllegalArgumentException> { Neo2612LootEntityPredicates.migrate(source, "loot_table/conflict.json") }
    }
}
