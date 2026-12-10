package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612VanillaItemPropertiesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun pass() = Neo2612ResourcesPass(MigrationEngine.context(MigrationRoutes.planner.plan(
        PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true), Neo2612ItemVisuals())
    private fun fixture(property: String): Path = temp.resolve("input").createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/resources/assets/example/models/item/display.json", """
            {"parent":"minecraft:item/generated","textures":{"layer0":"example:item/display"},
             "overrides":[{"predicate":{"$property":1},"model":"example:item/display_active"}]}
        """)
    }

    @Test fun `vanilla per-item lookup preserves missing callback and held-stack identity semantics`() {
        val input = fixture("blocking")
        val result = pass().apply(input)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val definition = legacyItemModelChild(Json.parseToJsonElement(input.resolve("src/main/resources/assets/example/items/display.json").readText()), "example:display")
        assertEquals("example:modporter_legacy_overrides", definition["type"]!!.jsonPrimitive.content)
        val predicate = definition["overrides"]!!.jsonArray.single().jsonObject["predicates"]!!.jsonArray.single().jsonObject
        assertEquals("example:modporter_legacy_property", predicate["property"]!!.jsonPrimitive.content)
        assertEquals("minecraft:blocking", predicate["id"]!!.jsonPrimitive.content)
        assertEquals("example:item/display", definition["fallback"]!!.jsonObject["model"]!!.jsonPrimitive.content)
        assertEquals(1, predicate["threshold"]!!.jsonPrimitive.int)
        val contract = input.resolve("src/main/resources/assets/example/modporter/legacy_item_visuals.json")
        assertEquals(buildJsonObject {
            putJsonArray("properties") { add("minecraft:blocking") }
            put("colors", false)
        }, Json.parseToJsonElement(contract.readText()))
        execute(input.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java"))
        assertEquals(0, pass().apply(input).changeCount)
    }

    @Test fun `unknown minecraft and custom predicates retain atomic refusal`() {
        for ((index, property) in listOf("minecraft:not_a_builtin", "other:custom").withIndex()) {
            val input = temp.resolve("unknown-$index").createDirectories()
            put(input, "gradle.properties", "mod_id=example\n")
            val model = put(input, "src/main/resources/assets/example/models/item/display.json",
                """{"overrides":[{"predicate":{"$property":1},"model":"example:item/active"}]}""")
            val before = model.readText()
            val result = pass().apply(input)
            assertTrue(result.errors.isNotEmpty())
            assertEquals(before, model.readText())
            assertFalse(input.resolve("src/main/resources/assets/example/items/display.json").exists())
            assertFalse(input.resolve("src/main/resources/assets/example/modporter/legacy_item_visuals.json").exists())
            assertFalse(input.resolve("src/main/java").exists())
        }
    }

    private fun execute(helper: Path) {
        val api = temp.resolve("api")
        val sources = mapOf(
            "com/mojang/serialization/Codec.java" to "package com.mojang.serialization; public class Codec<T> { public MapCodec<T> fieldOf(String s) { return new MapCodec<>(); } }",
            "com/mojang/serialization/MapCodec.java" to "package com.mojang.serialization; public class MapCodec<T> { public <R> MapCodec<R> xmap(java.util.function.Function<T,R> f, java.util.function.Function<R,T> g) { return new MapCodec<>(); } }",
            "net/minecraft/resources/Identifier.java" to """
                package net.minecraft.resources;
                public record Identifier(String value) {
                    public static final com.mojang.serialization.Codec<Identifier> CODEC = new com.mojang.serialization.Codec<>();
                    public static Identifier parse(String s) { return new Identifier(s); }
                    public static Identifier fromNamespaceAndPath(String n, String p) { return parse(n+":"+p); }
                }
            """,
            "net/minecraft/util/ExtraCodecs.java" to "package net.minecraft.util; public class ExtraCodecs { public static final com.mojang.serialization.Codec<Integer> NON_NEGATIVE_INT = new com.mojang.serialization.Codec<>(); }",
            // The generated colour registration takes ItemLikes and rejects AIR.
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike { net.minecraft.world.item.Item asItem(); }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike { public Item asItem() { return this; } }",
            "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item SHIELD = new Item(), OTHER = new Item(), AIR = new Item(); }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public record ItemStack(Item getItem) { public ItemStack copy() { return new ItemStack(getItem); } }",
            "net/minecraft/world/entity/ItemOwner.java" to "package net.minecraft.world.entity; public interface ItemOwner {}",
            "net/minecraft/world/entity/decoration/ItemFrame.java" to "package net.minecraft.world.entity.decoration; public class ItemFrame implements net.minecraft.world.entity.ItemOwner {}",
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity implements ItemOwner {
                    private final boolean using; private final net.minecraft.world.item.ItemStack stack;
                    public LivingEntity(boolean using, net.minecraft.world.item.ItemStack stack) { this.using=using; this.stack=stack; }
                    public boolean isUsingItem() { return using; } public net.minecraft.world.item.ItemStack getUseItem() { return stack; }
                }
            """,
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel {}",
            "net/minecraft/client/color/item/ItemTintSource.java" to """
                package net.minecraft.client.color.item;
                public interface ItemTintSource {
                    int calculate(net.minecraft.world.item.ItemStack s, net.minecraft.client.multiplayer.ClientLevel l, net.minecraft.world.entity.LivingEntity e);
                    com.mojang.serialization.MapCodec<?> type();
                }
            """,
            "net/minecraft/client/renderer/item/properties/numeric/RangeSelectItemModelProperty.java" to """
                package net.minecraft.client.renderer.item.properties.numeric;
                public interface RangeSelectItemModelProperty {
                    float get(net.minecraft.world.item.ItemStack s, net.minecraft.client.multiplayer.ClientLevel l, net.minecraft.world.entity.ItemOwner e, int seed);
                    com.mojang.serialization.MapCodec<?> type();
                }
            """,
            "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT }",
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/fml/common/EventBusSubscriber.java" to "package net.neoforged.fml.common; public @interface EventBusSubscriber { String modid(); net.neoforged.api.distmarker.Dist[] value(); }",
            "net/neoforged/neoforge/client/event/RegisterRangeSelectItemModelPropertyEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterRangeSelectItemModelPropertyEvent { public void register(net.minecraft.resources.Identifier i, com.mojang.serialization.MapCodec<?> c) {} }",
            "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterColorHandlersEvent { public static class ItemTintSources { public void register(net.minecraft.resources.Identifier i, com.mojang.serialization.MapCodec<?> c) {} } }",
            "org/jspecify/annotations/Nullable.java" to "package org.jspecify.annotations; @java.lang.annotation.Target({java.lang.annotation.ElementType.TYPE_USE}) public @interface Nullable {}",
            "probe/Driver.java" to """
                package probe;
                import net.minecraft.world.item.*;
                import net.minecraft.world.entity.*;
                import net.minecraft.resources.Identifier;
                import com.modporter.generated.example.v2612.client.LegacyItemVisuals;
                public class Driver {
                    static void equal(float expected, float actual) { if (Float.compare(expected, actual)!=0) throw new AssertionError(expected+" != "+actual); }
                    public static void run() {
                        var key=Identifier.parse("minecraft:blocking"); var property=new LegacyItemVisuals.Numeric(key);
                        var shield=new ItemStack(Items.SHIELD); var copy=new ItemStack(Items.SHIELD); var other=new ItemStack(Items.OTHER);
                        equal(0,property.get(shield,null,null,0));
                        equal(0,property.get(shield,null,new LivingEntity(false,shield),0));
                        equal(1,property.get(shield,null,new LivingEntity(true,shield),0));
                        equal(0,property.get(shield,null,new LivingEntity(true,copy),0));
                        equal(Float.NEGATIVE_INFINITY,property.get(other,null,new LivingEntity(true,other),0));
                        equal(Float.NEGATIVE_INFINITY,new LegacyItemVisuals.Numeric(Identifier.parse("minecraft:unknown")).get(shield,null,null,0));
                        LegacyItemVisuals.registerProperty(Items.OTHER,key,(s,l,e,seed)->0.75F);
                        equal(0.75F,property.get(other,null,null,0));
                        var tint=new LegacyItemVisuals.Tint(0);
                        if (tint.calculate(other,null,null)!=-1) throw new AssertionError("expected -1 for unregistered item tint");
                        LegacyItemVisuals.registerColor((s,l)->0x609860,Items.SHIELD);
                        if (tint.calculate(shield,null,null)!=0xFF609860) throw new AssertionError("expected 24-bit rgb tint promoted to opaque ARGB");
                        LegacyItemVisuals.registerColor((s,l)->{ if (s == shield) throw new AssertionError("expected copied stack in tint callback"); return 0x609860; }, Items.SHIELD);
                        if (tint.calculate(shield,null,null)!=0xFF609860) throw new AssertionError("expected copied stack tint promoted to opaque ARGB");
                        LegacyItemVisuals.registerColor((s,l)->0x80112233,Items.OTHER);
                        if (tint.calculate(other,null,null)!=0x80112233) throw new AssertionError("expected explicit alpha preserved");
                    }
                }
            """)
        val files = sources.map { (name, text) -> put(api, name, text).toString() } + helper.toString()
        val output = temp.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        val result = assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-d", output.toString(), "-proc:none") + files).toTypedArray())
        assertEquals(0, result, diagnostics.toString())
        URLClassLoader(arrayOf(output.toUri().toURL()), null).use { it.loadClass("probe.Driver").getMethod("run").invoke(null) }
    }
}
