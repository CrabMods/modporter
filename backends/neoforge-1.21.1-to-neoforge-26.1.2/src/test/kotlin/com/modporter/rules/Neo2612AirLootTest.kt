package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612AirLoot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612AirLootTest {
    @TempDir lateinit var temp: Path
    private val helper = "com.modporter.generated.example.v2612.loot.LegacyAirLootItem"
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun run(vararg source: String): Pair<String, Map<Path, String>> {
        val project = temp.resolve("project").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/level/storage/loot/LootTable.java", "package net.minecraft.world.level.storage.loot; public class LootTable { public static class Builder {} }")
        put(api, "net/minecraft/world/level/storage/loot/entries/LootItem.java", """
            package net.minecraft.world.level.storage.loot.entries;
            public class LootItem { public static Object lootTableItem(net.minecraft.world.level.ItemLike item) { return null; } }
        """)
        put(api, "net/minecraft/data/loot/BlockLootSubProvider.java", """
            package net.minecraft.data.loot;
            public abstract class BlockLootSubProvider {
                public net.minecraft.world.level.storage.loot.LootTable.Builder createSingleItemTable(net.minecraft.world.level.ItemLike drop) { return null; }
            }
        """)
        source.forEachIndexed { index, text -> put(project, "src/main/java/example/Source$index.java", text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val units = source.map { LexicalPreservingPrinter.setup(JavaParser(config).parse(it).result.orElseThrow()) }
        val rule = Neo2612AirLoot(project, units, solver)
        val actions = units.flatMap { rule.plan(it) }; actions.forEach { it() }
        val output = units.joinToString("\n") {
            val printed = LexicalPreservingPrinter.print(it)
            assertEquals(JavaParser().parse(it.toString()).result.orElseThrow(), JavaParser().parse(printed).result.orElseThrow(), printed)
            printed
        }
        return output to rule.generated()
    }
    @Test fun `inherited block loot single item tables get one virtual override at the top source provider`() {
        val (output, files) = run("""
            package example;
            import net.minecraft.data.loot.BlockLootSubProvider;
            abstract class Source0 extends BlockLootSubProvider {}
        """.trimIndent(), "package example; class Source1 extends Source0 {}")
        assertEquals(1, Regex("createSingleItemTable\\(").findAll(output).count(), output)
        assertTrue(output.contains("$helper.lootTableItem(drop)"), output)
        assertTrue(output.contains("this.applyExplosionCondition(drop,"), output)
        assertEquals(1, files.size)
        assertTrue(files.values.single().contains("modid = \"example\""))
    }
    @Test fun `authored override is retained and its direct factories and method references are transported`() {
        val (output, _) = run("""
            package example;
            import net.minecraft.data.loot.BlockLootSubProvider;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.level.storage.loot.entries.LootItem;
            import static net.minecraft.world.level.storage.loot.entries.LootItem.lootTableItem;
            class Source0 extends BlockLootSubProvider {
                public LootTable.Builder createSingleItemTable(ItemLike drop) { return null; }
                Object direct(ItemLike item) { return lootTableItem(item); }
                Object qualified(ItemLike item) { return LootItem.lootTableItem(item); }
                java.util.function.Function<ItemLike,Object> factory = LootItem::lootTableItem;
            }
        """.trimIndent())
        assertEquals(1, Regex("createSingleItemTable\\(").findAll(output).count(), output)
        assertEquals(2, Regex(Regex.escape("$helper.lootTableItem(item)")).findAll(output).count(), output)
        assertTrue(output.contains("$helper::lootTableItem"), output)
        assertFalse(output.contains("applyExplosionCondition"), output)
    }
    @Test fun `unrelated factories are unchanged and add no support`() {
        val text = "package example; class Source0 { static Object lootTableItem(Object v) { return v; } Object v = lootTableItem(null); }"
        val (output, files) = run(text)
        assertEquals(text, output); assertTrue(files.isEmpty())
    }
    @Test fun `effectful static qualifier refuses before applying any source edit`() {
        val error = assertFailsWith<IllegalArgumentException> { run("""
            package example;
            import net.minecraft.world.level.storage.loot.entries.LootItem;
            class Source0 { LootItem receiver() { return null; } Object test() { return receiver().lootTableItem(null); } }
        """.trimIndent()) }
        assertTrue(error.message!!.contains("evaluation-preserving"), error.message)
    }
    @Test fun `authored ancestor override is retained by descendants`() {
        val (output, files) = run("""
            package example;
            import net.minecraft.data.loot.BlockLootSubProvider;
            class Source0 extends BlockLootSubProvider {
                public net.minecraft.world.level.storage.loot.LootTable.Builder createSingleItemTable(net.minecraft.world.level.ItemLike drop) { return null; }
            }
        """.trimIndent(), "package example; class Source1 extends Source0 {}")
        assertEquals(1, Regex("createSingleItemTable\\(").findAll(output).count(), output)
        assertTrue(files.isEmpty())
    }

    @Test fun `checked-in loot retains the AIR entry's weight functions conditions and composite ordering`() {
        val loot = Json.parseToJsonElement("""
            {"pools":[{"rolls":1,"entries":[{"type":"minecraft:alternatives","children":[
                {"type":"item","name":"air","weight":3,"quality":2,
                    "functions":[{"function":"example:custom"}],
                    "conditions":[{"condition":"minecraft:survives_explosion"}]},
                {"type":"minecraft:item","name":"example:air"},
                {"type":"minecraft:item","name":"minecraft:stone"}
            ]}]}],"random_sequence":"example:test"}
        """.trimIndent())
        val migrated = Neo2612AirLoot.migrateResource(loot) { "example:modporter_legacy_air" }
        fun entries(value: kotlinx.serialization.json.JsonElement) = value.jsonObject.getValue("pools")
            .jsonArray.single().jsonObject.getValue("entries").jsonArray.single().jsonObject.getValue("children").jsonArray
        val before = entries(loot)
        val after = entries(migrated)
        assertEquals(Json.parseToJsonElement(""""example:modporter_legacy_air""""), after[0].jsonObject["type"])
        assertEquals(before[0].jsonObject - "type" - "name", after[0].jsonObject - "type")
        assertEquals(before.drop(1), after.drop(1))
        assertEquals(loot.jsonObject.getValue("random_sequence"), migrated.jsonObject.getValue("random_sequence"))
        assertEquals(migrated, Neo2612AirLoot.migrateResource(migrated) { error("Already migrated") })
    }
}
