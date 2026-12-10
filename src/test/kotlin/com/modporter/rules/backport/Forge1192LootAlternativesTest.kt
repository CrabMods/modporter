package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192LootAlternativesTest {
    @TempDir lateinit var root: Path
    private val caller get() = root.resolve("src/main/java/test/Typing.java")
    private val resource get() = root.resolve("src/main/resources/data/first/loot_modifiers/control.json")
    private val other get() = root.resolve("src/main/resources/data/first/custom/control.json")
    private val code = """
        package test;
        import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
        import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
        class Typing {
           LootItemCondition value(LootItemCondition.Builder a, LootItemCondition.Builder b) {
               return AnyOfCondition.anyOf(a, b).build();
           }
        }
    """.trimIndent()
    private val authored = """
        { "type": "first:copy",
         "diagnostic": "minecraft:any_of",
         "private": {"condition": "custom:any_of", "terms": []},
         "conditions": [{"condition": "minecraft:any_of", "terms": [
           {"condition": "minecraft:random_chance", "chance":0.25},
           {"condition": "minecraft:inverted", "term":{"condition": "minecraft:any_of", "terms":[]}},
           {"condition": "custom:any_of", "terms":[]}
         ]}]
        }
    """.trimIndent()

    @Test fun `keeps order exact bytes outside native condition IDs and unrelated use untouched`() {
        for (p in listOf(caller, resource, other)) p.parent.createDirectories()
        caller.writeText(code)
        resource.writeText(authored)
        other.writeText(authored)
        val preview = Forge1192LootAlternatives.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(code, caller.readText())
        assertEquals(authored, resource.readText())
        assertEquals(preview, Forge1192LootAlternatives.apply(root))
        assertEquals(code.replace("AnyOfCondition.anyOf", "AlternativeLootItemCondition.alternative")
            .replace("predicates.AnyOfCondition;", "predicates.AlternativeLootItemCondition;"),caller.readText())
        assertEquals(authored.replace("\"condition\": \"minecraft:any_of\"", "\"condition\": \"minecraft:alternative\""),resource.readText())
        assertEquals(authored,other.readText())
        val again=Forge1192LootAlternatives.apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty(),again.toString())
    }

    @Test fun `fails closed on ambiguous and invalid conditions before editing Java`() {
        caller.parent.createDirectories()
        resource.parent.createDirectories()
        caller.writeText(code)
        for (bad in listOf(authored.replace("\"terms\":[]","\"terms\":false"),
            authored.replace("\"type\": \"first:copy\"", "\"type\": \"first:other\", \"type\": \"first:copy\""))) {
            resource.writeText(bad)
            val result=Forge1192LootAlternatives.apply(root)
            assertTrue(result.changes.isEmpty() && result.errors.size==1,result.toString())
            assertEquals(code,caller.readText())
            assertEquals(bad,resource.readText())
        }
    }
}
