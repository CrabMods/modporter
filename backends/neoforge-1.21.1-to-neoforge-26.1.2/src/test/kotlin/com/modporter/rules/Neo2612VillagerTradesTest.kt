package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612VillagerTrades
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612VillagerTradesTest {
    @TempDir lateinit var temp: Path

    @Test fun `an unrelated library needs neither mod metadata nor trade resources`() {
        val unit = JavaParser().parse("class Library {}").result.orElseThrow()
        val planner = Neo2612VillagerTrades(temp.resolve("library"), listOf(unit))
        assertTrue(planner.plan(unit).isEmpty())
        assertTrue(planner.generated().isEmpty())
    }

    @Test fun `consumed listener documentation remains in the source owner`() {
        val input = fixture("comments", standardHandler().replace("@SubscribeEvent", "/** retained trade documentation */\n    @SubscribeEvent"))
        val planner = Neo2612VillagerTrades(input.root, input.units)
        input.units.forEach { unit -> planner.plan(unit).forEach { it() } }
        val text = Neo2612PrintedSource.restoreLostComments(input.trades, LexicalPreservingPrinter.print(input.trades), input.parser).first
        assertTrue(text.contains("retained trade documentation"), text)
        Neo2612PrintedSource.verify(input.trades, text, input.parser)
    }

    private data class Fixture(val root: Path, val parser: JavaParser, val units: List<CompilationUnit>, val trades: CompilationUnit)

    private fun put(root: Path, path: String, text: String): Path = root.resolve(path).also {
        it.parent.createDirectories(); it.writeText(text)
    }

    private fun fixture(name: String, handler: String = standardHandler(), extraSource: Map<String, String> = emptyMap(),
                        registryTransform: (String) -> String = { it }, extraApi: Map<String, String> = emptyMap()): Fixture {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        (apiSources() + extraApi).forEach { (path, source) ->
            val parsed = JavaParser().parse(source)
            assertTrue(parsed.isSuccessful, "Invalid API fixture $path: ${parsed.problems}")
            put(api, path, source)
        }
        val java = root.resolve("src/main/java")
        put(java, "example/ExampleMod.java", "package example; public class ExampleMod { public static final String MODID = \"example\"; }")
        put(java, "example/ItemRegistry.java", registryTransform(itemRegistry()))
        put(java, "example/TradeEvents.java", handler)
        extraSource.forEach { (path, source) -> put(java, path, source) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(java, config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val files = Files.walk(java).use { stream -> stream.filter { it.extension == "java" }.sorted().toList() }
        val units = files.map { file ->
            val result = parser.parse(file)
            assertTrue(result.isSuccessful, "$file: ${result.problems}")
            LexicalPreservingPrinter.setup(result.result.orElseThrow())
        }
        return Fixture(root, parser, units, units.single { it.primaryTypeName.orElse("") == "TradeEvents" })
    }

    @Test fun `all five source tuples become definitions and ordered profession tags`() {
        val fixture = fixture("five")
        val migration = Neo2612VillagerTrades(fixture.root, fixture.units)
        val generated = migration.generated()
        assertEquals(9, generated.size)
        generated.forEach { (path, text) ->
            assertTrue(path.toString().endsWith(".json"))
            Json.parseToJsonElement(text)
            assertFalse(path.exists(), "planning must not write $path")
        }
        fun definition(result: String) = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/$result.json") }.value
        val expected = listOf(
            listOf("minecraft:emerald", "64.0", "example:lucky_clover", "4.0", "example:knife"),
            listOf("minecraft:emerald", "48.0", "example:lucky_clover", "4.0", "example:cleaver"),
            listOf("minecraft:emerald", "20.0", "example:bad_apple", "4.0", "example:red_frame_glasses"),
            listOf("minecraft:emerald", "11.0", "example:broccoli", "4.0", "example:glitch_particle"),
            listOf("minecraft:emerald", "32.0", "example:giant_carrot", "1.0", "example:todays_menu")
        )
        listOf("knife", "cleaver", "red_frame_glasses", "glitch_particle", "todays_menu").zip(expected).forEach { (result, tuple) ->
            val json = Json.parseToJsonElement(definition(result)).jsonObject
            assertEquals(tuple[0], json.getValue("wants").jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals(tuple[1], json.getValue("wants").jsonObject.getValue("count").jsonPrimitive.content)
            assertEquals(tuple[2], json.getValue("additional_wants").jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals(tuple[3], json.getValue("additional_wants").jsonObject.getValue("count").jsonPrimitive.content)
            assertEquals(tuple[4], json.getValue("gives").jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals("1", json.getValue("gives").jsonObject.getValue("count").jsonPrimitive.content)
            assertEquals("1.0", json.getValue("max_uses").jsonPrimitive.content)
            assertEquals("30.0", json.getValue("xp").jsonPrimitive.content)
            assertEquals("0.0", json.getValue("reputation_discount").jsonPrimitive.content)
        }
        val butcher = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/tags/villager_trade/butcher/level_5.json") }.value
        assertEquals(listOf(
            "example:modporter/legacy_villager_trade/butcher/level_5/cleaver",
            "example:modporter/legacy_villager_trade/butcher/level_5/todays_menu"
        ), Json.parseToJsonElement(butcher).jsonObject.getValue("values").jsonArray.map { it.jsonPrimitive.content })
        assertFalse(migration.notes().isEmpty())
        assertTrue(migration.notes().any { "named random sequence" in it.text && "three for librarian" in it.text })
        assertTrue(migration.notes().any { "world reload" in it.text })
        assertTrue(migration.notes().any { it.section == "Required native validation" && "trade_rebalance" in it.text })
    }

    @Test fun `planned removal reparses and drops empty subscriber imports`() {
        val fixture = fixture("remove")
        val migration = Neo2612VillagerTrades(fixture.root, fixture.units)
        migration.plan(fixture.trades).forEach { it() }
        val printed = LexicalPreservingPrinter.print(fixture.trades)
        assertFalse("addVillagerTrades" in printed)
        assertFalse("@EventBusSubscriber" in printed)
        assertFalse("SubscribeEvent" in printed)
        assertTrue(fixture.parser.parse(printed).isSuccessful, printed)
    }

    @Test fun `duplicate result ids are ordered in one fixture`() {
        val parser = JavaParser()
        val source = parser.parse(standardHandler()).result.orElseThrow()
        val handler = source.findFirst(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElseThrow()
        val duplicateTrade = parser.parseStatement("""
            if (event.getType() == VillagerProfession.WEAPONSMITH) {
                List<VillagerTrades.ItemListing> more = event.getTrades().get(5);
                more.add(new BasicItemListing(new ItemStack(Items.EMERALD, 1), new ItemStack(ItemRegistry.BROCCOLI.get(), 1),
                    new ItemStack(ItemRegistry.KNIFE.get(), 1), 1, 30, 0));
            }
        """.trimIndent()).result.orElseThrow()
        handler.body.orElseThrow().addStatement(duplicateTrade)
        val fixture = fixture("duplicate-real", source.toString())
        val generated = Neo2612VillagerTrades(fixture.root, fixture.units).generated()
        assertTrue(generated.keys.any { it.toString().replace('\\', '/').endsWith("/knife.json") })
        assertTrue(generated.keys.any { it.toString().replace('\\', '/').endsWith("/knife__2.json") })
        val tag = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/weaponsmith/level_5.json") }.value
        assertEquals(listOf(
            "example:modporter/legacy_villager_trade/weaponsmith/level_5/knife",
            "example:modporter/legacy_villager_trade/weaponsmith/level_5/knife__2"
        ), Json.parseToJsonElement(tag).jsonObject.getValue("values").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun `deferred register namespace is read from a source constant`() {
        val fixture = fixture("namespace", extraSource = mapOf(
            "example/ExampleMod.java" to "package example; public class ExampleMod { public static final String MODID = \"other\"; }"
        ))
        val failure = assertFailsWith<IllegalArgumentException> {
            Neo2612VillagerTrades(fixture.root, fixture.units)
        }
        assertTrue("Item DeferredRegister namespace other is not the project mod id example" in failure.message.orEmpty())
    }

    @Test fun `identical resources are idempotent and different resources refuse`() {
        val fixture = fixture("collision")
        val migration = Neo2612VillagerTrades(fixture.root, fixture.units)
        val generated = migration.generated()
        val first = generated.entries.first()
        first.key.parent.createDirectories(); first.key.writeText(first.value)
        assertEquals(first.value, Neo2612VillagerTrades(fixture.root, fixture.units).generated().getValue(first.key))
        first.key.writeText("{}\n")
        val failure = assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(fixture.root, fixture.units).generated() }
        assertTrue("conflicts" in failure.message.orEmpty())
    }

    @Test fun `shadowed profession and side effects refuse atomically`() {
        val shadow = standardHandler().replace("VillagerProfession.WEAPONSMITH", "FakeProfession.WEAPONSMITH")
        val fake = "package example; class FakeProfession { static final net.minecraft.world.entity.npc.villager.VillagerProfession WEAPONSMITH = net.minecraft.world.entity.npc.villager.VillagerProfession.WEAPONSMITH; }"
        val shadowFixture = fixture("shadow", shadow, mapOf("example/FakeProfession.java" to fake))
        val before = LexicalPreservingPrinter.print(shadowFixture.trades)
        assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(shadowFixture.root, shadowFixture.units) }
        assertEquals(before, LexicalPreservingPrinter.print(shadowFixture.trades))

        val sideEffect = standardHandler().replace("        if (event.getType()", "        System.out.println(\"effect\");\n        if (event.getType()")
        val sideFixture = fixture("effect", sideEffect)
        val sideBefore = LexicalPreservingPrinter.print(sideFixture.trades)
        assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(sideFixture.root, sideFixture.units) }
        assertEquals(sideBefore, LexicalPreservingPrinter.print(sideFixture.trades))
    }

    @Test fun `handler calls references and manual registration refuse`() {
        val cases = listOf(
            "call" to mapOf("example/Use.java" to "package example; class Use { void x(net.neoforged.neoforge.event.village.VillagerTradesEvent e) { TradeEvents.addVillagerTrades(e); } }"),
            "reference" to mapOf("example/Use.java" to "package example; class Use { java.util.function.Consumer<net.neoforged.neoforge.event.village.VillagerTradesEvent> x = TradeEvents::addVillagerTrades; }"),
            "manual" to mapOf("example/Use.java" to "package example; class Use { void x(net.neoforged.bus.api.IEventBus bus) { bus.register(TradeEvents.class); } }")
        )
        for ((name, extra) in cases) {
            val fixture = fixture(name, extraSource = extra)
            assertFailsWith<IllegalArgumentException>(name) { Neo2612VillagerTrades(fixture.root, fixture.units) }
        }
    }

    @Test fun `oversized and unproven item stack limits refuse`() {
        val oversized = fixture("oversized", registryTransform = { source ->
            source.replaceFirst("new Item(defaultBuilder())", "new Item(defaultBuilder().stacksTo(1))").also { assertNotEquals(source, it) }
        })
        val limit = assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(oversized.root, oversized.units) }
        assertTrue(limit.message.orEmpty().contains("stack") || limit.message.orEmpty().contains("maximum"), limit.message)
        val unproven = fixture("unproven", registryTransform = { source ->
            source.replaceFirst("new Item(defaultBuilder())", "new Item(dynamicProperties())")
                .replace("    private static Item.Properties defaultBuilder()", "    private static Item.Properties dynamicProperties() { Item.Properties p = new Item.Properties(); return p; }\n    private static Item.Properties defaultBuilder()")
                .also { assertNotEquals(source, it) }
        })
        val helper = assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(unproven.root, unproven.units) }
        assertTrue(helper.message.orEmpty().contains("one return expression"), helper.message)
    }

    @Test fun `inline merchant offer lambdas and wanderer trades omit optional additional_wants and drop static imports`() {
        val combined = """
            package example;
            import net.minecraft.world.entity.npc.villager.VillagerProfession;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.trading.MerchantOffer;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            import net.neoforged.neoforge.event.village.WandererTradesEvent;
            import static example.ExampleMod.MODID;
            import static example.ItemRegistry.KNIFE;
            import static example.ItemRegistry.CLEAVER;
            @EventBusSubscriber(modid = MODID)
            public class TradeEvents {
                @SubscribeEvent
                public static void onVillager(VillagerTradesEvent event) {
                    if (event.getType() == VillagerProfession.FARMER) {
                        event.getTrades().get(1).add((entity, random) ->
                            new MerchantOffer(new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 10), new ItemStack(KNIFE.get(), 1), 16, 2, 0.05F));
                    }
                }
                @SubscribeEvent
                public static void onWanderer(WandererTradesEvent event) {
                    event.getGenericTrades().add((entity, random) ->
                        new MerchantOffer(new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 15), new ItemStack(KNIFE.get(), 1), 12, 1, 0.05F));
                    event.getRareTrades().add((entity, random) ->
                        new MerchantOffer(new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 25),
                            java.util.Optional.of(new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 2)),
                            new ItemStack(CLEAVER.get()), 4, 5, 0.2F));
                }
            }
        """.trimIndent()
        val f = fixture("inline-wanderer", combined)
        val migration = Neo2612VillagerTrades(f.root, f.units)
        val generated = migration.generated()
        assertEquals(6, generated.size)
        val farmerDef = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/farmer/level_1/knife.json") }.value
        val farmerObj = Json.parseToJsonElement(farmerDef).jsonObject
        assertFalse("additional_wants" in farmerObj)
        assertEquals("10.0", farmerObj.getValue("wants").jsonObject.getValue("count").jsonPrimitive.content)
        val commonTag = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/tags/villager_trade/wandering_trader/common.json") }.value
        assertEquals(listOf("example:modporter/legacy_villager_trade/wandering_trader/common/knife"),
            Json.parseToJsonElement(commonTag).jsonObject.getValue("values").jsonArray.map { it.jsonPrimitive.content })
        val uncommonDef = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/wandering_trader/uncommon/cleaver.json") }.value
        val uncommonObj = Json.parseToJsonElement(uncommonDef).jsonObject
        assertEquals("2.0", uncommonObj.getValue("additional_wants").jsonObject.getValue("count").jsonPrimitive.content)
        assertEquals("1", uncommonObj.getValue("gives").jsonObject.getValue("count").jsonPrimitive.content)

        migration.plan(f.trades).forEach { it() }
        val printed = LexicalPreservingPrinter.print(f.trades)
        assertFalse("@EventBusSubscriber" in printed, printed)
        assertFalse("MODID" in printed, printed)
        assertFalse("KNIFE" in printed, printed)
        assertFalse("WandererTradesEvent" in printed, printed)
        assertTrue(f.parser.parse(printed).isSuccessful, printed)
    }

    @Test fun `merchant offer lambda using entity or random parameter refuses atomically`() {
        val dynamicLambda = """
            package example;
            import net.minecraft.world.entity.npc.villager.VillagerProfession;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.trading.ItemCost;
            import net.minecraft.world.item.trading.MerchantOffer;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            @EventBusSubscriber
            public class TradeEvents {
                @SubscribeEvent
                public static void onVillager(VillagerTradesEvent event) {
                    if (event.getType() == VillagerProfession.FARMER) {
                        event.getTrades().get(1).add((entity, random) ->
                            new MerchantOffer(new ItemCost(Items.EMERALD, random.nextInt(5) + 1), new ItemStack(ItemRegistry.KNIFE.get(), 1), 16, 2, 0.05F));
                    }
                }
            }
        """.trimIndent()
        val f = fixture("dynamic-lambda", dynamicLambda)
        val failure = assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(f.root, f.units) }
        assertTrue("entity/random" in failure.message.orEmpty(), failure.message)
    }

    @Test fun `wrapper registrations parameterized properties key path guards and helper listings migrate cleanly`() {
        val registryWithWrappers = """
            package example;
            import java.util.LinkedHashSet;
            import java.util.Set;
            import java.util.function.Supplier;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.*;
            public class ItemRegistry {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, ExampleMod.MODID);
                public static final Set<Supplier<Item>> TAB = new LinkedHashSet<>();
                public static Supplier<Item> registerWithTab(String name, Supplier<Item> sup) {
                    Supplier<Item> entry = ITEMS.register(name, sup);
                    TAB.add(entry);
                    return entry;
                }
                private static Item.Properties foodBuilder(Object tag) { return new Item.Properties().food(tag); }
                private static Item.Properties stackedBuilder(int count) { return new Item.Properties().stacksTo(count); }
                public static final Supplier<Item> KNIFE = registerWithTab("knife", () -> new Item(foodBuilder(new Object())));
                public static final Supplier<Item> CLEAVER = registerWithTab("cleaver", () -> new Item(stackedBuilder(16)) { void marker() {} });
            }
        """.trimIndent()
        val handler = """
            package example;
            import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
            import java.util.List;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.npc.VillagerTrades;
            import net.minecraft.world.entity.npc.villager.VillagerProfession;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.ItemLike;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.common.BasicItemListing;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            import net.neoforged.neoforge.event.village.WandererTradesEvent;
            import example.ExampleConfig;
            @EventBusSubscriber(modid = ExampleMod.MODID)
            class TradeEvents {
                @SubscribeEvent
                public static void onVillager(VillagerTradesEvent event) {
                    if (!ExampleConfig.ENABLE_VILLAGER.get()) return;
                    Int2ObjectMap<List<VillagerTrades.ItemListing>> trades = event.getTrades();
                    VillagerProfession profession = event.getType();
                    ResourceLocation key = BuiltInRegistries.VILLAGER_PROFESSION.getKey(profession);
                    if (key == null) return;
                    if (key.getPath().equals("farmer")) {
                        trades.get(1).add(emeraldForItems(ItemRegistry.KNIFE.get(), 26, 16, 2));
                        trades.get(2).add(emeraldForItems(ItemRegistry.CLEAVER.get(), 8, 12, 5));
                    }
                }
                @SubscribeEvent
                public static void onWanderer(WandererTradesEvent event) {
                    if (ExampleConfig.ENABLE_WANDERER.get()) {
                        event.getGenericTrades().add(itemForEmerald(ItemRegistry.KNIFE.get(), 4, 3));
                    }
                }
                public static BasicItemListing emeraldForItems(ItemLike item, int count, int maxTrades, int xp) {
                    return new BasicItemListing(new ItemStack(item, count), new ItemStack(Items.EMERALD), maxTrades, xp, 0.05F);
                }
                public static BasicItemListing itemForEmerald(ItemLike item, int maxTrades, int xp) {
                    return new BasicItemListing(1, new ItemStack(item), maxTrades, xp, 0.05F);
                }
            }
        """.trimIndent()
        val extraSources = mapOf(
            "example/ExampleConfig.java" to """
                package example;
                import java.util.function.Supplier;
                public class ExampleConfig {
                    public static Supplier<Boolean> ENABLE_VILLAGER = () -> true;
                    public static Supplier<Boolean> ENABLE_WANDERER = () -> true;
                }
            """.trimIndent()
        )
        val extraApi = mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources; public class ResourceLocation {
                public String getPath(){return "";}
                public static ResourceLocation withDefaultNamespace(String p){return new ResourceLocation();}
                public static ResourceLocation fromNamespaceAndPath(String ns, String p){return new ResourceLocation();}
                public static ResourceLocation parse(String id){return new ResourceLocation();} }
            """.trimIndent(),
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> { net.minecraft.resources.ResourceLocation getKey(T v); }",
            "net/minecraft/core/registries/BuiltInRegistries.java" to "package net.minecraft.core.registries; public class BuiltInRegistries { public static final net.minecraft.core.Registry<net.minecraft.world.entity.npc.villager.VillagerProfession> VILLAGER_PROFESSION = null; }",
            "net/neoforged/neoforge/common/BasicItemListing.java" to """
                package net.neoforged.neoforge.common; public class BasicItemListing implements net.minecraft.world.entity.npc.VillagerTrades.ItemListing {
                public BasicItemListing(net.minecraft.world.item.ItemStack a, net.minecraft.world.item.ItemStack b, net.minecraft.world.item.ItemStack c, int uses, int xp, float multiplier) {}
                public BasicItemListing(net.minecraft.world.item.ItemStack a, net.minecraft.world.item.ItemStack b, int uses, int xp, float multiplier) {}
                public BasicItemListing(int emeralds, net.minecraft.world.item.ItemStack a, int uses, int xp, float multiplier) {} }
            """.trimIndent()
        )
        val f = fixture("wrapper-guards", handler, extraSources, registryTransform = { registryWithWrappers }, extraApi = extraApi)
        val migration = Neo2612VillagerTrades(f.root, f.units)
        val generated = migration.generated()
        val guardJavaEntry = generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/villagertrades/LegacyVillagerTradeGuards.java") }
        assertTrue("// SPDX-License-Identifier: Apache-2.0" in guardJavaEntry.value, guardJavaEntry.value)
        assertTrue(JavaParser().parse(guardJavaEntry.value).isSuccessful, guardJavaEntry.value)
        assertTrue("example.TradeEvents.modporterVillagerTradeGuard_0()" in guardJavaEntry.value, guardJavaEntry.value)
        assertTrue("example.TradeEvents.modporterVillagerTradeGuard_1()" in guardJavaEntry.value, guardJavaEntry.value)

        val knifeTrade = Json.parseToJsonElement(
            generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/farmer/level_1/emerald.json") }.value
        ).jsonObject
        val pred0 = knifeTrade.getValue("merchant_predicate").jsonObject
        assertEquals("example:modporter_legacy_villager_trade_guard", pred0.getValue("condition").jsonPrimitive.content)
        assertEquals("0", pred0.getValue("guard").jsonPrimitive.content)

        val wandererTrade = Json.parseToJsonElement(
            generated.entries.single { it.key.toString().replace('\\', '/').endsWith("/wandering_trader/common/knife.json") }.value
        ).jsonObject
        val pred1 = wandererTrade.getValue("merchant_predicate").jsonObject
        assertEquals("1", pred1.getValue("guard").jsonPrimitive.content)

        migration.plan(f.trades).forEach { it() }
        val printed = LexicalPreservingPrinter.print(f.trades)
        assertTrue("public class TradeEvents" in printed, printed)
        assertTrue("modporterVillagerTradeGuard_0" in printed, printed)
        assertTrue("modporterVillagerTradeGuard_1" in printed, printed)
        assertTrue("ExampleConfig" in printed, printed)
        assertFalse("BasicItemListing" in printed, printed)
        assertFalse("VillagerTradesEvent" in printed, printed)
        assertFalse("WandererTradesEvent" in printed, printed)
        assertFalse("emeraldForItems" in printed, printed)
        assertTrue(f.parser.parse(printed).isSuccessful, printed)
    }

    @Test fun `escaped listing helper and event-dependent guard refuse atomically`() {
        val extraApi = mapOf(
            "net/neoforged/neoforge/common/BasicItemListing.java" to """
                package net.neoforged.neoforge.common; public class BasicItemListing implements net.minecraft.world.entity.npc.VillagerTrades.ItemListing {
                public BasicItemListing(net.minecraft.world.item.ItemStack a, net.minecraft.world.item.ItemStack b, net.minecraft.world.item.ItemStack c, int uses, int xp, float multiplier) {}
                public BasicItemListing(int emeralds, net.minecraft.world.item.ItemStack a, int uses, int xp, float multiplier) {} }
            """.trimIndent()
        )
        val escapedHelperHandler = """
            package example;
            import net.minecraft.world.entity.npc.villager.VillagerProfession;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.common.BasicItemListing;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            @EventBusSubscriber
            public class TradeEvents {
                @SubscribeEvent
                public static void onVillager(VillagerTradesEvent event) {
                    if (event.getType() == VillagerProfession.FARMER) {
                        event.getTrades().get(1).add(helperTrade(ItemRegistry.KNIFE.get()));
                    }
                }
                public static BasicItemListing helperTrade(ItemLike item) {
                    return new BasicItemListing(1, new ItemStack(item), 12, 2, 0.05F);
                }
            }
        """.trimIndent()
        val f1 = fixture("escaped-helper", escapedHelperHandler,
            extraSource = mapOf("example/Caller.java" to "package example; class Caller { Object x() { return TradeEvents.helperTrade(ItemRegistry.KNIFE.get()); } }"),
            extraApi = extraApi)
        val err1 = assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(f1.root, f1.units) }
        assertTrue("outside the planned pure trade listeners" in err1.message.orEmpty(), err1.message)

        val impureGuardHandler = """
            package example;
            import net.minecraft.world.entity.npc.villager.VillagerProfession;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.common.BasicItemListing;
            import net.neoforged.neoforge.event.village.VillagerTradesEvent;
            @EventBusSubscriber
            public class TradeEvents {
                @SubscribeEvent
                public static void onVillager(VillagerTradesEvent event) {
                    if (event.getTrades() == null) return;
                    if (event.getType() == VillagerProfession.FARMER) {
                        event.getTrades().get(1).add(new BasicItemListing(1, new ItemStack(ItemRegistry.KNIFE.get()), 12, 2, 0.05F));
                    }
                }
            }
        """.trimIndent()
        val f2 = fixture("impure-guard", impureGuardHandler, extraApi = extraApi)
        assertFailsWith<IllegalArgumentException> { Neo2612VillagerTrades(f2.root, f2.units) }
    }

    private fun itemRegistry() = """
        package example;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.world.item.Item;
        import net.neoforged.neoforge.registries.*;
        public class ItemRegistry {
            public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, ExampleMod.MODID);
            public static final DeferredHolder<Item, Item> LUCKY_CLOVER = ITEMS.register("lucky_clover", () -> new Item(defaultBuilder())); // lucky
            public static final DeferredHolder<Item, Item> BAD_APPLE = ITEMS.register("bad_apple", () -> new Item(defaultBuilder()));
            public static final DeferredHolder<Item, Item> BROCCOLI = ITEMS.register("broccoli", () -> new Item(defaultBuilder()));
            public static final DeferredHolder<Item, Item> GIANT_CARROT = ITEMS.register("giant_carrot", () -> new Item(defaultBuilder()));
            public static final DeferredHolder<Item, Item> KNIFE = ITEMS.register("knife", () -> new Item(defaultBuilder()));
            public static final DeferredHolder<Item, Item> CLEAVER = ITEMS.register("cleaver", () -> new Item(defaultBuilder()));
            public static final DeferredHolder<Item, Item> RED_FRAME_GLASSES = ITEMS.register("red_frame_glasses", () -> new Item(defaultBuilder().stacksTo(1)));
            public static final DeferredHolder<Item, Item> GLITCH_PARTICLE = ITEMS.register("glitch_particle", () -> new Item(defaultBuilder().stacksTo(1)));
            public static final DeferredHolder<Item, Item> TODAYS_MENU = ITEMS.register("todays_menu", () -> new Item(defaultBuilder().stacksTo(1)));
            private static Item.Properties defaultBuilder() { return new Item.Properties(); }
        }
    """.trimIndent()

    private fun standardHandler() = """
        package example;
        import java.util.List;
        import net.minecraft.world.entity.npc.villager.VillagerProfession;
        import net.minecraft.world.entity.npc.VillagerTrades;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.neoforge.common.BasicItemListing;
        import net.neoforged.neoforge.event.village.VillagerTradesEvent;
        @EventBusSubscriber
        public class TradeEvents {
            @SubscribeEvent
            public static void addVillagerTrades(VillagerTradesEvent event) {
                if (event.getType() == VillagerProfession.WEAPONSMITH) {
                    List<VillagerTrades.ItemListing> trade5 = event.getTrades().get(5);
                    trade5.add(new BasicItemListing(new ItemStack(Items.EMERALD, 64), new ItemStack(ItemRegistry.LUCKY_CLOVER.get(), 4),
                        new ItemStack(ItemRegistry.KNIFE.get(), 1), 1, 30, 0));
                }
                if (event.getType() == VillagerProfession.BUTCHER) {
                    List<VillagerTrades.ItemListing> trade5 = event.getTrades().get(5);
                    trade5.add(new BasicItemListing(new ItemStack(Items.EMERALD, 48), new ItemStack(ItemRegistry.LUCKY_CLOVER.get(), 4),
                        new ItemStack(ItemRegistry.CLEAVER.get(), 1), 1, 30, 0));
                }
                if (event.getType() == VillagerProfession.LIBRARIAN) {
                    List<VillagerTrades.ItemListing> trade5 = event.getTrades().get(5);
                    trade5.add(new BasicItemListing(new ItemStack(Items.EMERALD, 20), new ItemStack(ItemRegistry.BAD_APPLE.get(), 4),
                        new ItemStack(ItemRegistry.RED_FRAME_GLASSES.get(), 1), 1, 30, 0));
                }
                if (event.getType() == VillagerProfession.FARMER) {
                    List<VillagerTrades.ItemListing> trade5 = event.getTrades().get(5);
                    trade5.add(new BasicItemListing(new ItemStack(Items.EMERALD, 11), new ItemStack(ItemRegistry.BROCCOLI.get(), 4),
                        new ItemStack(ItemRegistry.GLITCH_PARTICLE.get(), 1), 1, 30, 0));
                }
                if (event.getType() == VillagerProfession.BUTCHER) {
                    List<VillagerTrades.ItemListing> trade5 = event.getTrades().get(5);
                    trade5.add(new BasicItemListing(new ItemStack(Items.EMERALD, 32), new ItemStack(ItemRegistry.GIANT_CARROT.get(), 1),
                        new ItemStack(ItemRegistry.TODAYS_MENU.get(), 1), 1, 30, 0));
                }
            }
        }
    """.trimIndent()

    private fun apiSources() = mapOf(
        "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = new Object(); }",
        "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike { public Item(Properties p) {} public static class Properties {
            public Properties stacksTo(int n){return this;} public Properties durability(int n){return this;} public Properties rarity(Object x){return this;}
            public Properties food(Object x){return this;} public Properties fireResistant(){return this;} } }
        """.trimIndent(),
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack(net.minecraft.world.level.ItemLike item) {} public ItemStack(net.minecraft.world.level.ItemLike item, int count) {} }",
        "net/minecraft/world/item/trading/ItemCost.java" to "package net.minecraft.world.item.trading; public class ItemCost { public ItemCost(net.minecraft.world.level.ItemLike item) {} public ItemCost(net.minecraft.world.level.ItemLike item, int count) {} }",
        "net/minecraft/world/item/trading/MerchantOffer.java" to """
            package net.minecraft.world.item.trading; public class MerchantOffer {
            public MerchantOffer(ItemCost buy, net.minecraft.world.item.ItemStack result, int maxUses, int xp, float mult) {}
            public MerchantOffer(ItemCost buy, java.util.Optional<ItemCost> costB, net.minecraft.world.item.ItemStack result, int maxUses, int xp, float mult) {} }
        """.trimIndent(),
        "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item EMERALD = new Item(new Item.Properties()); }",
        "net/minecraft/world/entity/npc/villager/VillagerProfession.java" to """
            package net.minecraft.world.entity.npc.villager; public class VillagerProfession {
            public static final VillagerProfession WEAPONSMITH=new VillagerProfession(), BUTCHER=new VillagerProfession(), LIBRARIAN=new VillagerProfession(), FARMER=new VillagerProfession(); }
        """.trimIndent(),
        "net/minecraft/world/entity/npc/VillagerTrades.java" to "package net.minecraft.world.entity.npc; public class VillagerTrades { public interface ItemListing {} }",
        "net/neoforged/neoforge/common/BasicItemListing.java" to """
            package net.neoforged.neoforge.common; public class BasicItemListing implements net.minecraft.world.entity.npc.VillagerTrades.ItemListing {
            public BasicItemListing(net.minecraft.world.item.ItemStack a, net.minecraft.world.item.ItemStack b, net.minecraft.world.item.ItemStack c, int uses, int xp, float multiplier) {} }
        """.trimIndent(),
        "net/neoforged/neoforge/event/village/VillagerTradesEvent.java" to """
            package net.neoforged.neoforge.event.village; public class VillagerTradesEvent {
            public net.minecraft.world.entity.npc.villager.VillagerProfession getType(){return null;}
            public it.unimi.dsi.fastutil.ints.Int2ObjectMap<java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>> getTrades(){return null;} }
        """.trimIndent(),
        "net/neoforged/neoforge/event/village/WandererTradesEvent.java" to """
            package net.neoforged.neoforge.event.village; public class WandererTradesEvent {
            public java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing> getGenericTrades(){return null;}
            public java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing> getRareTrades(){return null;} }
        """.trimIndent(),
        "it/unimi/dsi/fastutil/ints/Int2ObjectFunction.java" to "package it.unimi.dsi.fastutil.ints; public interface Int2ObjectFunction<V> { V get(int key); }",
        "it/unimi/dsi/fastutil/ints/Int2ObjectMap.java" to "package it.unimi.dsi.fastutil.ints; public interface Int2ObjectMap<V> extends Int2ObjectFunction<V> {}",
        "net/neoforged/neoforge/registries/DeferredHolder.java" to "package net.neoforged.neoforge.registries; public class DeferredHolder<T,I extends T> { public I get(){return null;} }",
        "net/neoforged/neoforge/registries/DeferredRegister.java" to """
            package net.neoforged.neoforge.registries; public class DeferredRegister<T> {
            public static <T> DeferredRegister<T> create(Object key,String namespace){return null;}
            public <I extends T> DeferredHolder<T,I> register(String name,java.util.function.Supplier<? extends I> factory){return null;} }
        """.trimIndent(),
        "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
        "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus { void register(Object value); }",
        "net/neoforged/fml/common/EventBusSubscriber.java" to "package net.neoforged.fml.common; public @interface EventBusSubscriber { String modid() default \"\"; }"
    )
}
