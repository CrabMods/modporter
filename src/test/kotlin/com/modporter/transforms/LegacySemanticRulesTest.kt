package com.modporter.transforms

import com.github.javaparser.StaticJavaParser
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import com.modporter.resources.ResourceMigrationPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacySemanticRulesTest {
    @TempDir lateinit var temp: Path

    @Test
    fun wildcardBindingIsPreserved() {
        val java = temp.resolve("src/main/java/example").createDirectories().resolve("Probe.java")
        val source = """
            package example;
            import thirdparty.*;
            class Probe { Object value() { return RegistryAccess.EMPTY; } }
        """.trimIndent() + "\n"
        java.writeText(source)
        val result = TextReplacementPass(MappingDatabase.loadDefault()).apply(temp)
        assertEquals(source, java.readText())
        assertEquals(0, result.errorCount)
        assertFalse(result.changes.any { it.file == java })
    }

    @Test
    fun pinnedExternalRecipeShapeKeepsCountAndChance() {
        temp.resolve("build.gradle").writeText("""dependencies { runtimeOnly "maven.modrinth:farmers-delight:1.21.1-1.3.4" }""")
        val recipe = temp.resolve("src/main/resources/data/example/recipes")
            .createDirectories().resolve("cutting.json")
        recipe.writeText("""
            {
              "type": "farmersdelight:cutting",
              "ingredients": [{"item": "example:cabbage"}],
              "tool": {"tag": "c:tools/knife"},
              "result": [{"item": "example:sliced_cabbage", "count": 2, "chance": 0.5}]
            }
        """.trimIndent())
        val pass = ResourceMigrationPass(MappingDatabase.loadDefault())
        val migrated = pass.apply(temp)
        val output = temp.resolve("src/main/resources/data/example/recipe/cutting.json")
        val result = Json.parseToJsonElement(output.readText()).jsonObject["result"]!!.jsonArray.single().jsonObject
        val item = result["item"]!!.jsonObject
        assertEquals("example:sliced_cabbage", item["id"]!!.jsonPrimitive.content)
        assertEquals("2", item["count"]!!.jsonPrimitive.content)
        assertEquals("0.5", result["chance"]!!.jsonPrimitive.content)
        assertFalse("count" in result)
        assertTrue(migrated.changes.any { it.ruleId == "res-recipe-result-entry-id" })
        assertFalse(pass.apply(temp).changes.any { it.ruleId == "res-recipe-result-entry-id" })
    }

    @Test
    fun commentedRecipeDependencyDoesNotSupplyCodecEvidence() {
        temp.resolve("build.gradle").writeText("""// runtimeOnly "maven.modrinth:farmers-delight:1.21.1-1.3.4"""")
        val recipe = temp.resolve("src/main/resources/data/example/recipes")
            .createDirectories().resolve("cutting.json")
        recipe.writeText("""{"type":"farmersdelight:cutting","result":[{"item":"example:slice","count":2}]}""")
        val pass = ResourceMigrationPass(MappingDatabase.loadDefault())
        assertFalse(pass.apply(temp).changes.any { it.ruleId == "res-recipe-result-entry-id" })
        val output = temp.resolve("src/main/resources/data/example/recipe/cutting.json")
        val result = Json.parseToJsonElement(output.readText()).jsonObject["result"]!!.jsonArray.single().jsonObject
        assertEquals("example:slice", result["item"]!!.jsonPrimitive.content)
        assertEquals("2", result["count"]!!.jsonPrimitive.content)
    }

    @Test
    fun postHurtRetainsConditionsActionsAndRandomDuration() {
        val callback = fixture("attacker != null && victim.isInWater()")
        val original = callback.readText()
        val result = TextReplacementPass(MappingDatabase.loadDefault()).apply(temp)
        assertEquals(0, result.errorCount, (result.errors + result.refusals).joinToString())
        val migrated = callback.readText()
        assertTrue("victim.isInWater()" in migrated)
        assertTrue("victim.heal(2)" in migrated)
        assertTrue("victim.getRandom().nextInt(level)" in migrated)
        assertTrue("CALLBACK.doPostHurt(" in migrated)
        assertTrue("example:modporter/post_hurt/reactive" in effectJson().readText())
        assertTrue(result.changes.any { it.ruleId == "legacy-enchantment-post-hurt" && it.file == callback })
        assertEquals(1, result.ruleOutcomes().single { it.ruleId == "legacy-enchantment-post-hurt" }.accepted)
        assertSameCallbackBehavior(original, migrated)
    }

    @Test
    fun unprovenNullAttackerCallbackIsRefusedBeforeRetiringRegistration() {
        val callback = fixture("victim.isInWater()")
        val pass = TextReplacementPass(MappingDatabase.loadDefault())
        val preview = pass.analyze(temp)
        val result = pass.apply(temp)
        assertEquals(preview.refusals, result.refusals)
        assertEquals("legacy-enchantment-post-hurt", result.refusals.single().ruleId)
        assertEquals(callback, result.refusals.single().file)
        assertEquals(1, result.ruleOutcomes().single { it.ruleId == "legacy-enchantment-post-hurt" }.refused)
        assertTrue("victim.heal(2)" in callback.readText())
        assertFalse(effectJson().exists())
        assertTrue("ENCHANTMENTS.register(\"reactive\"" in callback.resolveSibling("ModEnchantments.java").readText())
    }

    @Test
    fun nestedEnchantmentWithAnUntransportedCallbackCannotBeRetired() {
        val file = temp.resolve("src/main/java/example").createDirectories().resolve("Nested.java")
        file.writeText("""
            package example;
            import net.minecraft.world.item.enchantment.Enchantment;
            class Nested {
                private static class Reactive extends Enchantment {
                    public void doPostHurt(LivingEntity victim, Entity attacker, int level) {
                        victim.heal(level);
                    }
                }
            }
        """.trimIndent())
        val result = TextReplacementPass(MappingDatabase.loadDefault()).apply(temp)
        assertEquals("legacy-enchantment-post-hurt", result.refusals.single().ruleId)
        assertTrue("victim.heal(level)" in file.readText())
        assertFalse(result.changes.any { it.ruleId == "custom-enchantment-remove-subclasses" })
    }

    private fun effectJson() = temp.resolve("src/generated/resources/data/example/enchantment/reactive.json")

    private fun assertSameCallbackBehavior(source: String, migrated: String) {
        fun body(text: String) = StaticJavaParser.parse(text).getClassByName("Reactive").orElseThrow()
            .getMethodsByName("doPostHurt").single().body.orElseThrow()
        val java = temp.resolve("PostHurtProbe.java")
        java.writeText("""
            public class PostHurtProbe {
                static class Entity {
                    int fire;
                    void setSecondsOnFire(int seconds) { fire = seconds; }
                    void igniteForSeconds(int seconds) { fire = seconds; }
                }
                static class LivingEntity {
                    final java.util.Random random = new java.util.Random(42);
                    boolean wet;
                    int healed;
                    boolean isInWater() { return wet; }
                    java.util.Random getRandom() { return random; }
                    void heal(int amount) { healed += amount; }
                }
                static void source(LivingEntity victim, Entity attacker, int level) ${body(source)}
                static void target(LivingEntity victim, Entity attacker, int level) ${body(migrated)}
                public static String trace(boolean before, boolean wet) {
                    LivingEntity victim = new LivingEntity();
                    victim.wet = wet;
                    Entity attacker = new Entity();
                    if (before) source(victim, attacker, 3);
                    else target(victim, attacker, 3);
                    return attacker.fire + ":" + victim.healed + ":" + victim.random.nextInt();
                }
            }
        """.trimIndent())
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-d", temp.toString(), java.toString()))
        URLClassLoader(arrayOf(temp.toUri().toURL())).use { loader ->
            val trace = loader.loadClass("PostHurtProbe").getMethod("trace", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            for (wet in listOf(false, true)) {
                assertEquals(trace.invoke(null, true, wet), trace.invoke(null, false, wet))
            }
        }
    }

    private fun fixture(guard: String): Path {
        val source = temp.resolve("src/main/java/example").createDirectories()
        source.resolve("ExampleMod.java").writeText("""
            package example;
            final class ExampleMod { public static final String MODID = "example"; }
        """.trimIndent())
        source.resolve("ModEnchantments.java").writeText("""
            package example;
            import net.minecraft.world.item.enchantment.Enchantment;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            final class ModEnchantments {
                public static final DeferredRegister<Enchantment> ENCHANTMENTS = DeferredRegister.create(ForgeRegistries.ENCHANTMENTS, ExampleMod.MODID);
                public static final DeferredHolder<Enchantment, Enchantment> REACTIVE = ENCHANTMENTS.register("reactive", () -> new Reactive(Enchantment.Rarity.COMMON));
            }
        """.trimIndent())
        return source.resolve("Reactive.java").also { callback ->
            callback.writeText("""
                package example;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.entity.EquipmentSlot;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.enchantment.Enchantment;
                import net.minecraft.world.item.enchantment.EnchantmentCategory;
                public class Reactive extends Enchantment {
                    public Reactive(Rarity rarity) {
                        super(rarity, EnchantmentCategory.ARMOR, new EquipmentSlot[]{EquipmentSlot.CHEST});
                    }
                    @Override
                    public void doPostHurt(LivingEntity victim, Entity attacker, int level) {
                        if ($guard) {
                            attacker.setSecondsOnFire(2 + victim.getRandom().nextInt(level));
                            victim.heal(2);
                        }
                    }
                }
            """.trimIndent())
        }
    }
}
