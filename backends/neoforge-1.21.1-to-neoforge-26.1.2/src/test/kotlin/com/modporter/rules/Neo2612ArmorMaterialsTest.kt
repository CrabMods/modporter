package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612EquipmentAssets
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ArmorMaterialsTest {
    companion object {
        /** The 1.21.1 getArmorTexture body the corrected 0.4.0 forge->neo rule emits for a 1.20.1 `String type` override. */
        const val CORRECTED_TEXTURE = "String type = layer.texture(innerModel).getPath().endsWith(\"_overlay.png\") ? \"overlay\" : null;\n" +
            "return ResourceLocation.parse(String.format(Locale.ROOT, \"%s:textures/models/armor/%s_layer_%d%s.png\", textureLoc.getNamespace(), " +
            "textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1, type == null ? \"\" : String.format(Locale.ROOT, \"_%s\", type)));"
    }
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }

    /** 1.21.1 declaration shapes of the armour API (NeoForge 21.1 sources); bodies are irrelevant to the rewrite. */
    private fun fixture(label: String): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/Util.java", """
            package net.minecraft;
            public class Util {
                public static <T> T make(T object, java.util.function.Consumer<? super T> consumer) { return object; }
                public static <T, U, R> java.util.function.BiFunction<T, U, R> memoize(java.util.function.BiFunction<T, U, R> function) { return function; }
            }
        """)
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
        put(api, "org/spongepowered/asm/mixin/Shadow.java", "package org.spongepowered.asm.mixin; public @interface Shadow {}")
        put(api, "org/spongepowered/asm/mixin/Final.java", "package org.spongepowered.asm.mixin; public @interface Final {}")
        put(api, "org/spongepowered/asm/mixin/Unique.java", "package org.spongepowered.asm.mixin; public @interface Unique {}")
        put(api, "org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }")
        put(api, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }")
        put(api, "org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value(); }")
        put(api, "com/llamalad7/mixinextras/sugar/Local.java", "package com.llamalad7.mixinextras.sugar; public @interface Local {}")
        put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}")
        put(api, "net/minecraft/client/renderer/RenderType.java", """
            package net.minecraft.client.renderer;
            public class RenderType { public static RenderType armorCutoutNoCull(net.minecraft.resources.ResourceLocation texture) { return null; } }
        """)
        put(api, "net/minecraft/client/renderer/texture/OverlayTexture.java", "package net.minecraft.client.renderer.texture; public class OverlayTexture { public static final int NO_OVERLAY = 0; }")
        put(api, "net/minecraft/util/FastColor.java", """
            package net.minecraft.util;
            public class FastColor { public static class ARGB32 { public static int colorFromFloat(float a, float r, float g, float b) { return 0; } } }
        """)
        put(api, "net/minecraft/client/model/Model.java", """
            package net.minecraft.client.model;
            public abstract class Model { public abstract void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color); }
        """)
        put(api, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }")
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }")
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java",
            "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> extends CallbackInfo { public void setReturnValue(R value) {} }")
        put(api, "net/minecraft/world/item/armortrim/TrimPattern.java", "package net.minecraft.world.item.armortrim; public record TrimPattern(net.minecraft.resources.ResourceLocation assetId) {}")
        put(api, "net/minecraft/world/item/armortrim/TrimMaterial.java", """
            package net.minecraft.world.item.armortrim;
            public record TrimMaterial(String assetName) {
                public java.util.Map<net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial>, String> overrideArmorMaterials() { return java.util.Map.of(); }
            }
        """)
        put(api, "net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public class HumanoidArmorLayer<T, M extends net.minecraft.client.model.HumanoidModel<T>, A extends net.minecraft.client.model.HumanoidModel<T>> {
                public M getParentModel() { return null; }
            }
        """)
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java", """
            package net.minecraft.client.renderer;
            public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }
        """)
        put(api, "net/minecraft/client/model/HumanoidModel.java", """
            package net.minecraft.client.model;
            public class HumanoidModel<T> extends Model {
                public void copyPropertiesTo(HumanoidModel<T> model) {}
                @Override public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java",
            "package net.minecraft.world.entity; public class LivingEntity extends Entity { public net.minecraft.world.item.ItemStack getItemBySlot(EquipmentSlot slot) { return null; } }")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation parse(String id) { return null; }
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
                public String getPath() { return null; }
                public String getNamespace() { return null; }
            }
        """)
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public class ResourceKey<T> { public ResourceLocation location() { return null; } }")
        put(api, "net/minecraft/core/Holder.java", """
            package net.minecraft.core;
            public interface Holder<T> {
                T value();
                boolean is(net.minecraft.resources.ResourceKey<T> key);
                boolean is(Holder<T> other);
                java.util.Optional<net.minecraft.resources.ResourceKey<T>> unwrapKey();
                default net.minecraft.resources.ResourceKey<T> getKey() { return null; }
                static <T> Holder<T> direct(T value) { return null; }
            }
        """)
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public interface Codec<A> {}")
        put(api, "net/minecraft/core/Registry.java", """
            package net.minecraft.core;
            public interface Registry<T> {
                com.mojang.serialization.Codec<Holder<T>> holderByNameCodec();
                net.minecraft.resources.ResourceLocation getKey(T value);
            }
        """)
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            public class BuiltInRegistries { public static final net.minecraft.core.Registry<net.minecraft.world.item.ArmorMaterial> ARMOR_MATERIAL = null; }
        """)
        put(api, "net/minecraft/world/item/ArmorMaterials.java", """
            package net.minecraft.world.item;
            public class ArmorMaterials {
                public static final net.minecraft.core.Holder<ArmorMaterial> LEATHER = null;
                public static final net.minecraft.core.Holder<ArmorMaterial> GOLD = null;
                public static final net.minecraft.core.Holder<ArmorMaterial> TURTLE = null;
            }
        """)
        put(api, "net/minecraft/world/item/armortrim/ArmorTrim.java", """
            package net.minecraft.world.item.armortrim;
            public class ArmorTrim {
                public net.minecraft.resources.ResourceLocation outerTexture(net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial> material) { return null; }
                public net.minecraft.resources.ResourceLocation innerTexture(net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial> material) { return null; }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; public static final Object ARMOR_MATERIAL = null; }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<R> {
                public static <R> DeferredRegister<R> create(Object registry, String namespace) { return null; }
                public <I extends R> DeferredHolder<R, I> register(String name, java.util.function.Supplier<I> factory) { return null; }
                public void register(Object bus) {}
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredHolder<R, T extends R> implements net.minecraft.core.Holder<R> {
                public T get() { return null; }
                public R value() { return null; }
                public boolean is(net.minecraft.resources.ResourceKey<R> key) { return false; }
                public boolean is(net.minecraft.core.Holder<R> other) { return false; }
                public java.util.Optional<net.minecraft.resources.ResourceKey<R>> unwrapKey() { return null; }
                public net.minecraft.resources.ResourceKey<R> getKey() { return null; }
            }
        """)
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(api, "net/minecraft/sounds/SoundEvents.java", "package net.minecraft.sounds; public class SoundEvents { public static final net.minecraft.core.Holder<SoundEvent> ARMOR_EQUIP_IRON = null; }")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/EquipmentSlot.java", "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND, OFFHAND, FEET, LEGS, CHEST, HEAD, BODY }")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/neoforged/neoforge/common/extensions/IItemExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemExtension {
                default net.minecraft.resources.ResourceLocation getArmorTexture(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.Entity entity,
                    net.minecraft.world.entity.EquipmentSlot slot, net.minecraft.world.item.ArmorMaterial.Layer layer, boolean innerModel) { return null; }
                default boolean canEquip(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.EquipmentSlot armorType, net.minecraft.world.entity.LivingEntity entity) { return false; }
            }
        """)
        put(api, "net/neoforged/neoforge/client/extensions/common/IClientItemExtensions.java", """
            package net.neoforged.neoforge.client.extensions.common;
            public interface IClientItemExtensions { default Object getHumanoidArmorModel(Object living, net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.EquipmentSlot slot, Object model) { return model; } }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public final class ItemStack { public Item getItem() { return null; } }")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension, net.minecraft.world.level.ItemLike {
                public Item(Properties properties) {}
                public Object components() { return null; }
                public void initializeClient(java.util.function.Consumer<net.neoforged.neoforge.client.extensions.common.IClientItemExtensions> consumer) {}
                public static class Properties { public Properties durability(int value) { return this; } }
            }
        """)
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item SUGAR = null; public static final Item COPPER_INGOT = null; }")
        put(api, "com/google/common/base/Supplier.java", "package com.google.common.base; @FunctionalInterface public interface Supplier<T> extends java.util.function.Supplier<T> { T get(); }")
        put(api, "com/google/common/base/Suppliers.java", "package com.google.common.base; public final class Suppliers { public static <T> Supplier<T> memoize(Supplier<T> delegate) { return delegate; } }")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static final Ingredient EMPTY = new Ingredient();
                public static Ingredient of(net.minecraft.world.level.ItemLike... items) { return null; }
                public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
                public boolean test(net.minecraft.world.item.ItemStack stack) { return false; }
            }
        """)
        put(api, "net/minecraft/Util.java", """
            package net.minecraft;
            public final class Util {
                public static <T> T make(T object, java.util.function.Consumer<T> consumer) { consumer.accept(object); return object; }
            }
        """)
        put(api, "net/minecraft/world/item/ArmorMaterial.java", """
            package net.minecraft.world.item;
            public record ArmorMaterial(java.util.Map<ArmorItem.Type, Integer> defense, int enchantmentValue, net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> equipSound,
                java.util.function.Supplier<net.minecraft.world.item.crafting.Ingredient> repairIngredient, java.util.List<ArmorMaterial.Layer> layers, float toughness, float knockbackResistance) {
                public int getDefense(ArmorItem.Type type) { return 0; }
                public static final class Layer {
                    public Layer(net.minecraft.resources.ResourceLocation asset, String suffix, boolean dyeable) {}
                    public Layer(net.minecraft.resources.ResourceLocation asset) {}
                    public boolean dyeable() { return false; }
                    public net.minecraft.resources.ResourceLocation texture(boolean innerModel) { return null; }
                }
            }
        """)
        put(api, "net/minecraft/world/item/ArmorItem.java", """
            package net.minecraft.world.item;
            public class ArmorItem extends Item {
                public ArmorItem(net.minecraft.core.Holder<ArmorMaterial> material, ArmorItem.Type type, Item.Properties properties) { super(properties); }
                public net.minecraft.core.Holder<ArmorMaterial> getMaterial() { return null; }
                public ArmorItem.Type getType() { return null; }
                public net.minecraft.world.entity.EquipmentSlot getEquipmentSlot() { return null; }
                public static boolean dispenseArmor(Object source, ItemStack stack) { return false; }
                public static enum Type { HELMET, CHESTPLATE, LEGGINGS, BOOTS, BODY; public boolean hasTrims() { return true; } }
            }
        """)
        return source to api
    }

    private fun apply(source: Path, api: Path, assets: Neo2612EquipmentAssets = Neo2612EquipmentAssets()) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }, equipmentAssets = assets).apply(source)
    }

    @Test fun `nullable four argument armor delegate keeps original identity and wearer dispatch`() {
        for (altered in listOf(false, true)) {
            val (source, api) = fixture("forward-$altered")
            val imports = """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.EquipmentSlot;
                import net.minecraft.world.item.ItemStack;
            """.trimIndent()
            val signature = "HumanoidModel<?> getHumanoidArmorModel(LivingEntity living, ItemStack stack, EquipmentSlot slot, HumanoidModel<?> original)"
            put(api, "net/neoforged/neoforge/client/extensions/common/IClientItemExtensions.java", """
                ${imports.replace("package example;", "package net.neoforged.neoforge.client.extensions.common;")}
                public interface IClientItemExtensions { default $signature { return original; } }
            """)
            val declaration = put(source, "src/main/java/example/Renderer.java", """
                $imports
                public interface Renderer { $signature; }
            """)
            val holder = put(source, "src/main/java/example/Holder.java", """
                $imports
                import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
                public class Holder implements IClientItemExtensions {
                    interface Factory { Renderer choose(); }
                    Factory extension;
                    @Override public $signature {
                        if (extension.choose() != null)
                            return extension.choose().getHumanoidArmorModel(living, stack, ${if (altered) "EquipmentSlot.FEET" else "slot"}, original);
                        else return original;
                    }
                }
            """)
            val before = declaration.readText()
            val result = apply(source, api)
            if (altered) {
                assertTrue(result.errors.any { "reads the default model" in it }, result.errors.toString())
                assertEquals(before, declaration.readText())
            } else {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                val text = holder.readText()
                assertContains(text, "extension.choose().getHumanoidArmorModel(living, stack, slot, modporterOriginal)")
                assertContains(text, "return modporterOriginal;")
                assertContains(text, "LegacyArmorWearer.current()")
                assertContains(text, "EQUIPPABLE).slot()")
                assertFalse("LegacyArmorModelAdapter.of" in text)
                assertContains(declaration.readText(), "net.minecraft.client.model.Model getHumanoidArmorModel")
                assertContains(declaration.readText(), "net.minecraft.client.model.Model original")
            }
        }
    }

    private val registration = """
        private static DeferredHolder<ArmorMaterial, ArmorMaterial> register(Legacy legacy, Supplier<Holder<SoundEvent>> equipSound, boolean dyeable) {
            ResourceLocation texture = ResourceLocation.parse(legacy.getName());
            List<ArmorMaterial.Layer> layers = dyeable
                ? List.of(new ArmorMaterial.Layer(texture, "", true), new ArmorMaterial.Layer(texture, "_overlay", false))
                : List.of(new ArmorMaterial.Layer(texture));
            return ARMOR_MATERIALS.register(texture.getPath(), () -> {
                EnumMap<ArmorItem.Type, Integer> defense = new EnumMap<>(ArmorItem.Type.class);
                for (ArmorItem.Type type : new ArmorItem.Type[] { ArmorItem.Type.HELMET, ArmorItem.Type.CHESTPLATE, ArmorItem.Type.LEGGINGS, ArmorItem.Type.BOOTS }) {
                    defense.put(type, legacy.getDefenseForType(type));
                }
                return new ArmorMaterial(defense, legacy.getEnchantmentValue(), equipSound.get(),
                    legacy::getRepairIngredient, layers, legacy.getToughness(), legacy.getKnockbackResistance());
            });
        }
    """

    private fun materials(source: Path, dyeable: Boolean = false, helmetUnit: Int = 11) = put(source, "src/main/java/example/ModArmorMaterials.java", """
        package example;
        import net.minecraft.Util;
        import net.minecraft.sounds.SoundEvent;
        import net.minecraft.sounds.SoundEvents;
        import net.minecraft.world.item.ArmorItem;
        import net.minecraft.world.item.ArmorMaterial;
        import net.minecraft.world.item.crafting.Ingredient;
        import java.util.EnumMap;
        import java.util.function.Supplier;
        import java.util.List;
        import java.util.Optional;
        import net.minecraft.core.Holder;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.Item;
        import net.neoforged.neoforge.registries.DeferredHolder;
        import net.neoforged.neoforge.registries.DeferredRegister;

        public final class ModArmorMaterials {
            public static final DeferredRegister<ArmorMaterial> ARMOR_MATERIALS = DeferredRegister.create(Registries.ARMOR_MATERIAL, ModItems.MODID);
            public static final DeferredHolder<ArmorMaterial, ArmorMaterial> RUBY = register(Legacy.RUBY, () -> SoundEvents.ARMOR_EQUIP_IRON, $dyeable);
            public static final DeferredHolder<ArmorMaterial, ArmorMaterial> CLOTH = register(Legacy.CLOTH, () -> SoundEvents.ARMOR_EQUIP_IRON, false);
            $registration
            private static Optional<Legacy> legacy(Holder<ArmorMaterial> material) {
                if (material.is(RUBY.getKey())) return Optional.of(Legacy.RUBY);
                if (material.is(CLOTH.getKey())) return Optional.of(Legacy.CLOTH);
                return Optional.empty();
            }

            /** 1.20.1's ArmorItem took its durability from the material; 1.21.1's reads it from the item properties. */
            public static Item.Properties withDurability(Item.Properties properties, Holder<ArmorMaterial> material, ArmorItem.Type type) {
                return legacy(material).map(legacy -> properties.durability(legacy.getDurabilityForType(type))).orElse(properties);
            }

            private ModArmorMaterials() {
            }

            enum Legacy {
                RUBY(ModItems.MODID + ":ruby", 21, Util.make(new EnumMap<>(ArmorItem.Type.class), map -> {
                    map.put(ArmorItem.Type.BOOTS, 3);
                    map.put(ArmorItem.Type.LEGGINGS, 6);
                    map.put(ArmorItem.Type.CHESTPLATE, 7);
                    map.put(ArmorItem.Type.HELMET, 2);
                }), 15, 0.5F, () -> Ingredient.of(ModItems.RUBY.get())),
                CLOTH("cloth", 5, Util.make(new EnumMap<>(ArmorItem.Type.class), map -> {
                    map.put(ArmorItem.Type.BOOTS, 1);
                    map.put(ArmorItem.Type.LEGGINGS, 1);
                    map.put(ArmorItem.Type.CHESTPLATE, 1);
                    map.put(ArmorItem.Type.HELMET, 1);
                }), 0, 0F, () -> Ingredient.EMPTY);

                private static final EnumMap<ArmorItem.Type, Integer> TABLE = Util.make(new EnumMap<>(ArmorItem.Type.class), map -> {
                    map.put(ArmorItem.Type.BOOTS, 13);
                    map.put(ArmorItem.Type.LEGGINGS, 15);
                    map.put(ArmorItem.Type.CHESTPLATE, 16);
                    map.put(ArmorItem.Type.HELMET, $helmetUnit);
                });
                private final String name;
                private final int durability;
                private final EnumMap<ArmorItem.Type, Integer> defense;
                private final int enchantability;
                private final float toughness;
                private final Supplier<Ingredient> repair;

                Legacy(String name, int durability, EnumMap<ArmorItem.Type, Integer> defense, int enchantability, float toughness, Supplier<Ingredient> repair) {
                    this.name = name;
                    this.durability = durability;
                    this.defense = defense;
                    this.enchantability = enchantability;
                    this.toughness = toughness;
                    this.repair = repair;
                }

                public String getName() { return name; }
                public int getDurabilityForType(ArmorItem.Type type) { return TABLE.get(type) * this.durability; }
                public int getDefenseForType(ArmorItem.Type type) { return this.defense.get(type); }
                public int getEnchantmentValue() { return enchantability; }
                public float getToughness() { return toughness; }
                public Ingredient getRepairIngredient() { return repair.get(); }
                public float getKnockbackResistance() { return 0.0F; }
            }
        }
    """)

    private fun items(source: Path, extra: String = "") {
        put(source, "src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.*;
            public class ModItems {
                public static final String MODID = "example";
                public static final String ARMOR_DIR = MODID + ":textures/armor/";
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, MODID);
                public static final DeferredHolder<Item, Item> RUBY = ITEMS.register("ruby", () -> new Item(new Item.Properties()));
                public static final DeferredHolder<Item, ArmorItem> RUBY_HELMET = ITEMS.register("ruby_helmet", () -> new RubyArmorItem(ModArmorMaterials.RUBY, ArmorItem.Type.HELMET, new Item.Properties()));
                public static final DeferredHolder<Item, ArmorItem> RUBY_LEGGINGS = ITEMS.register("ruby_leggings", () -> new RubyArmorItem(ModArmorMaterials.RUBY, ArmorItem.Type.LEGGINGS, new Item.Properties()));
                public static final DeferredHolder<Item, Item> CLOTH_BOOTS = ITEMS.register("cloth_boots", () -> new ArmorItem(ModArmorMaterials.CLOTH, ArmorItem.Type.BOOTS, new Item.Properties()));
                public static void init(Object bus) { ModArmorMaterials.ARMOR_MATERIALS.register(bus); ITEMS.register(bus); }
                private static boolean armour(DeferredHolder<Item, Item> holder) { return holder.get() instanceof ArmorItem piece && piece.getType() != null; }
                static boolean probe() { return armour(CLOTH_BOOTS) || armour(RUBY); }
            }
        """)
        put(source, "src/main/java/example/RubyArmorItem.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.ItemStack;
            public class RubyArmorItem extends ArmorItem {
                public RubyArmorItem(Holder<ArmorMaterial> material, Type type, Properties properties) {
                    super(material, type, ModArmorMaterials.withDurability(properties, material, type));
                }

                @Override
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    $extra
                    if (slot == EquipmentSlot.LEGS) {
                        return ResourceLocation.parse(ModItems.ARMOR_DIR + "ruby_2.png");
                    } else {
                        return ResourceLocation.parse(ModItems.ARMOR_DIR + "ruby_1.png");
                    }
                }
            }
        """)
        val textures = source.resolve("src/main/resources/assets")
        textures.resolve("example/textures/armor").createDirectories()
        textures.resolve("example/textures/armor/ruby_1.png").writeBytes(byteArrayOf(1, 2, 3))
        textures.resolve("example/textures/armor/ruby_2.png").writeBytes(byteArrayOf(4, 5))
        textures.resolve("minecraft/textures/models/armor").createDirectories()
        textures.resolve("minecraft/textures/models/armor/cloth_layer_1.png").writeBytes(byteArrayOf(6))
    }

    /** An armour item of the vanilla GOLD material whose static override draws `example:gilded` textures (Create's diving gear shape). */
    private fun gilded(source: Path, body: String = CORRECTED_TEXTURE) {
        put(source, "src/main/java/example/GildedArmorItem.java", """
            package example;
            import java.util.Locale;
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.ItemStack;
            public class GildedArmorItem extends ArmorItem {
                protected final ResourceLocation textureLoc;
                public GildedArmorItem(Holder<ArmorMaterial> material, Type type, Properties properties, ResourceLocation textureLoc) {
                    super(material, type, properties);
                    this.textureLoc = textureLoc;
                }
                @Override
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    $body
                }
            }
        """)
        put(source, "src/main/java/example/GildedItems.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterials;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.*;
            public class GildedItems {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, ModItems.MODID);
                public static final DeferredHolder<Item, Item> GILDED_HELMET = ITEMS.register("gilded_helmet",
                    () -> new GildedArmorItem(ArmorMaterials.GOLD, ArmorItem.Type.HELMET, new Item.Properties(), ResourceLocation.fromNamespaceAndPath(ModItems.MODID, "gilded")));
                public static final DeferredHolder<Item, Item> GILDED_LEGGINGS = ITEMS.register("gilded_leggings",
                    () -> new GildedArmorItem(ArmorMaterials.GOLD, ArmorItem.Type.LEGGINGS, new Item.Properties(), ResourceLocation.fromNamespaceAndPath(ModItems.MODID, "gilded")));
            }
        """)
        val textures = source.resolve("src/main/resources/assets/example/textures/models/armor").createDirectories()
        textures.resolve("gilded_layer_1.png").writeBytes(byteArrayOf(7, 8))
        textures.resolve("gilded_layer_2.png").writeBytes(byteArrayOf(9))
    }

    /** A project ArmorTrim mixin of Create's shape: palette-suffixed sprites of its own for the CLOTH material. */
    private fun trimMixin(source: Path, at: String = "HEAD", compared: String = "ModArmorMaterials.CLOTH.getKey()") {
        put(source, "src/main/java/example/mixin/ArmorTrimMixin.java", """
            package example.mixin;
            import java.util.function.BiFunction;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.Unique;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            import example.ModArmorMaterials;
            import net.minecraft.Util;
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.armortrim.ArmorTrim;
            import net.minecraft.world.item.armortrim.TrimPattern;
            import net.minecraft.world.item.armortrim.TrimMaterial;
            @Mixin(ArmorTrim.class)
            public abstract class ArmorTrimMixin {
                @Shadow @Final private Holder<TrimMaterial> material;
                @Shadow @Final private Holder<TrimPattern> pattern;
                @Shadow private static String getColorPaletteSuffix(Holder<TrimMaterial> trimMaterial, Holder<ArmorMaterial> armorMaterial) { throw new AssertionError(); }
                @Unique
                private final BiFunction<Boolean, Holder<ArmorMaterial>, ResourceLocation> example${'$'}texture = Util.memoize((inner, material) -> {
                    String assetPath = pattern.value().assetId().getPath();
                    String colorSuffix = getColorPaletteSuffix(this.material, material);
                    return ResourceLocation.fromNamespaceAndPath("example", "trims/models/armor/cloth_" + assetPath + (inner ? "_leggings_" : "_") + colorSuffix);
                });
                @Inject(method = "innerTexture", at = @At("$at"), cancellable = true)
                private void example${'$'}inner(Holder<ArmorMaterial> armorMaterial, CallbackInfoReturnable<ResourceLocation> cir) {
                    if (armorMaterial.is($compared)) {
                        cir.setReturnValue(example${'$'}texture.apply(true, armorMaterial));
                    }
                }
                @Inject(method = "outerTexture", at = @At("HEAD"), cancellable = true)
                private void example${'$'}outer(Holder<ArmorMaterial> armorMaterial, CallbackInfoReturnable<ResourceLocation> cir) {
                    if (armorMaterial.is($compared)) {
                        cir.setReturnValue(example${'$'}texture.apply(false, armorMaterial));
                    }
                }
            }
        """)
        put(source, "src/main/resources/assets/minecraft/atlases/armor_trims.json", """
            {"sources": [{"type": "paletted_permutations", "textures": ["example:trims/models/armor/cloth_coast", "example:trims/models/armor/cloth_coast_leggings"],
              "palette_key": "minecraft:trims/color_palettes/trim_palette", "permutations": {"iron": "minecraft:trims/color_palettes/iron", "iron_darker": "minecraft:trims/color_palettes/iron_darker"}}]}
        """)
    }

    /**
     * Create's netherite backtank shape: a project HumanoidArmorLayer mixin hands marker items to their own drawing, which
     * draws layer_2 on the layer's inner model and layer_1 on its outer model (no glint, no trim) through a project accessor.
     */
    private fun layered(source: Path, extra: String = "") {
        put(source, "src/main/java/example/CustomRendered.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public interface CustomRendered {
                void renderArmorPiece(HumanoidArmorLayer<?, ?, ?> layer, PoseStack poseStack, MultiBufferSource bufferSource, LivingEntity entity, EquipmentSlot slot, int light, HumanoidModel<?> originalModel, ItemStack stack);
            }
        """)
        put(source, "src/main/java/example/Layered.java", """
            package example;
            import java.util.Map;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import example.mixin.LayerAccessor;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.Model;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.client.renderer.texture.OverlayTexture;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.util.FastColor;
            public interface Layered extends CustomRendered {
                @SuppressWarnings({ "unchecked", "rawtypes" })
                @Override
                default void renderArmorPiece(HumanoidArmorLayer<?, ?, ?> layer, PoseStack poseStack, MultiBufferSource bufferSource, LivingEntity entity, EquipmentSlot slot, int light, HumanoidModel<?> originalModel, ItemStack stack) {
                    if (!(stack.getItem() instanceof ArmorItem item)) {
                        return;
                    }
                    if (!item.canEquip(stack, slot, entity)) {
                        return;
                    }
                    $extra
                    LayerAccessor accessor = (LayerAccessor) layer;
                    Map<String, ResourceLocation> locationCache = LayerAccessor.example${'$'}cache();
                    boolean glint = stack.hasFoil();
                    HumanoidModel<?> innerModel = accessor.example${'$'}inner();
                    layer.getParentModel().copyPropertiesTo((HumanoidModel) innerModel);
                    accessor.example${'$'}visibility(innerModel, slot);
                    String locationStr2 = getArmorTextureLocation(entity, slot, stack, 2);
                    ResourceLocation location2 = locationCache.computeIfAbsent(locationStr2, ResourceLocation::parse);
                    renderModel(poseStack, bufferSource, light, item, innerModel, glint, 1.0F, 1.0F, 1.0F, location2);
                    HumanoidModel<?> outerModel = accessor.example${'$'}outer();
                    layer.getParentModel().copyPropertiesTo((HumanoidModel) outerModel);
                    accessor.example${'$'}visibility(outerModel, slot);
                    String locationStr1 = getArmorTextureLocation(entity, slot, stack, 1);
                    ResourceLocation location1 = locationCache.computeIfAbsent(locationStr1, ResourceLocation::parse);
                    renderModel(poseStack, bufferSource, light, item, outerModel, glint, 1.0F, 0.5F, 1.0F, location1);
                }

                private void renderModel(PoseStack poseStack, MultiBufferSource bufferSource, int light, ArmorItem item, Model model, boolean glint, float red, float green, float blue, ResourceLocation armorResource) {
                    VertexConsumer vertexconsumer = bufferSource.getBuffer(RenderType.armorCutoutNoCull(armorResource));
                    model.renderToBuffer(poseStack, vertexconsumer, light, OverlayTexture.NO_OVERLAY, FastColor.ARGB32.colorFromFloat(1.0F, red, green, blue));
                }

                String getArmorTextureLocation(LivingEntity entity, EquipmentSlot slot, ItemStack stack, int layer);
            }
        """)
        put(source, "src/main/java/example/TankItem.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.ItemStack;
            public class TankItem extends ArmorItem implements Layered {
                public TankItem(Holder<ArmorMaterial> material, Properties properties) { super(material, ArmorItem.Type.CHESTPLATE, properties); }
                @Override
                public String getArmorTextureLocation(LivingEntity entity, EquipmentSlot slot, ItemStack stack, int layer) {
                    return "example:textures/models/armor/tank_layer_" + layer + ".png";
                }
            }
        """)
        put(source, "src/main/java/example/mixin/LayerAccessor.java", """
            package example.mixin;
            import java.util.Map;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import org.spongepowered.asm.mixin.gen.Invoker;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.EquipmentSlot;
            @Mixin(HumanoidArmorLayer.class)
            public interface LayerAccessor {
                @Accessor("ARMOR_LOCATION_CACHE")
                static Map<String, ResourceLocation> example${'$'}cache() { throw new RuntimeException(); }
                @Accessor("innerModel")
                HumanoidModel<?> example${'$'}inner();
                @Accessor("outerModel")
                HumanoidModel<?> example${'$'}outer();
                @Invoker("setPartVisibility")
                void example${'$'}visibility(HumanoidModel<?> model, EquipmentSlot slot);
            }
        """)
        put(source, "src/main/java/example/mixin/LayerMixin.java", """
            package example.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            import com.llamalad7.mixinextras.sugar.Local;
            import com.mojang.blaze3d.vertex.PoseStack;
            import example.CustomRendered;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            @Mixin(HumanoidArmorLayer.class)
            public class LayerMixin {
                @Inject(
                    method = "renderArmorPiece(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;ILnet/minecraft/client/model/HumanoidModel;FFFFFF)V",
                    at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;getItem()Lnet/minecraft/world/item/Item;"),
                    cancellable = true
                )
                private void example${'$'}onRenderArmorPiece(PoseStack poseStack, MultiBufferSource bufferSource, LivingEntity entity, EquipmentSlot slot, int light, HumanoidModel<?> model, float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci, @Local ItemStack stack) {
                    if (stack.getItem() instanceof CustomRendered renderer) {
                        renderer.renderArmorPiece((HumanoidArmorLayer<?, ?, ?>) (Object) this, poseStack, bufferSource, entity, slot, light, model, stack);
                        ci.cancel();
                    }
                }
            }
        """)
    }

    @Test fun `a project layered armour drawing becomes a 26 1 2 renderArmorPiece handler submitting the inner and outer models`() {
        val (source, api) = fixture("layered")
        materials(source)
        items(source)
        layered(source)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val mixin = source.resolve("src/main/java/example/mixin/LayerMixin.java").readText()
        assertContains(mixin, "@Inject(method = \"renderArmorPiece\", at = @At(\"HEAD\"), cancellable = true)")
        assertContains(mixin, "net.minecraft.client.renderer.SubmitNodeCollector bufferSource")
        assertContains(mixin, "net.minecraft.client.renderer.entity.state.HumanoidRenderState model, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci)")
        assertContains(mixin, "if (stack.getItem() instanceof CustomRendered renderer) {")
        assertContains(mixin, "net.minecraft.world.entity.LivingEntity entity = com.modporter.generated.example.v2612.client.entity.LegacyArmorWearer.current();")
        assertContains(mixin, "renderer.renderArmorPiece((net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<?, ?, ?>) (Object) this, poseStack, bufferSource, entity, slot, light, model, stack);")
        assertFalse(mixin.contains("INVOKE"), mixin)
        val marker = source.resolve("src/main/java/example/CustomRendered.java").readText()
        assertContains(marker, "void renderArmorPiece(net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<?, ?, ?> layer, PoseStack poseStack, " +
            "net.minecraft.client.renderer.SubmitNodeCollector bufferSource, LivingEntity entity, EquipmentSlot slot, int light, " +
            "net.minecraft.client.renderer.entity.state.HumanoidRenderState originalModel, ItemStack stack);")
        assertFalse(marker.contains("import net.minecraft.client.renderer.MultiBufferSource;"), marker)
        val drawing = source.resolve("src/main/java/example/Layered.java").readText()
        assertContains(drawing, "if (!($pkg.LegacyArmorItems.view(stack.getItem()) instanceof $pkg.LegacyArmorItems.View item))")
        assertContains(drawing, "if (!item.item().canEquip(stack, slot, entity))")
        assertContains(drawing, "boolean glint = stack.hasFoil();")
        assertContains(drawing, "net.minecraft.client.model.Model<?> innerModel = $pkg.LegacyLayeredArmor.model(layer, originalModel, slot, true);")
        assertContains(drawing, "net.minecraft.resources.Identifier location2 = net.minecraft.resources.Identifier.parse(locationStr2);")
        assertContains(drawing, "$pkg.LegacyLayeredArmor.submit(bufferSource, 1, innerModel, originalModel, poseStack, light, 0xFFFFFFFF, location2);")
        assertContains(drawing, "net.minecraft.client.model.Model<?> outerModel = $pkg.LegacyLayeredArmor.model(layer, originalModel, slot, false);")
        // colorFromFloat(1, 1, 0.5, 1): green Mth.floor(0.5 * 255) = 127.
        assertContains(drawing, "$pkg.LegacyLayeredArmor.submit(bufferSource, 2, outerModel, originalModel, poseStack, light, 0xFFFF7FFF, location1);")
        assertContains(drawing, "String locationStr1 = getArmorTextureLocation(entity, slot, stack, 1);")
        for (gone in listOf("renderModel", "LayerAccessor", "copyPropertiesTo", "computeIfAbsent", "import net.minecraft.util.FastColor;", "import net.minecraft.client.model.HumanoidModel;")) {
            assertFalse(drawing.contains(gone), "$gone in\n$drawing")
        }
        val accessor = source.resolve("src/main/java/example/mixin/LayerAccessor.java").readText()
        assertContains(accessor, "@Mixin(HumanoidArmorLayer.class)")
        assertFalse(accessor.contains("@Accessor") || accessor.contains("@Invoker"), accessor)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyLayeredArmor.java").readText()
        assertContains(helper, "com.modporter.generated.example.v2612.mixin.LegacyArmorLayerModels models = (com.modporter.generated.example.v2612.mixin.LegacyArmorLayerModels) (Object) layer;")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyBabyArmor.java").isRegularFile())
        assertContains(source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyArmorLayerModels.java").readText(), "@Accessor(\"babyModelSet\")")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyArmorWearer.java").isRegularFile())
        assertTrue(result.notes.any { it.text.contains("Layered armour (example.Layered)") }, result.notes.joinToString { it.text })
    }

    @Test fun `layered armour drawings beyond the proven shape refuse with the drawing named`() {
        val cases = listOf(
            "buffers" to "bufferSource.getBuffer(null);",
            "model" to "originalModel.copyPropertiesTo(null);")
        for ((label, extra) in cases) {
            val (source, api) = fixture("layered-$label")
            materials(source)
            items(source)
            layered(source, extra)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains("example.Layered#renderArmorPiece") && it.contains("reads the 1.21.1 layer, buffers, armour model") },
                "$label: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(source), label)
        }
    }

    @Test fun `client-only layered armour exposes a server-safe descriptor and keeps typed rendering in its client holder`() {
        val (source, api) = fixture("client-layered")
        val distmarker = "net.neoforged.api.distmarker"
        put(api, "${distmarker.replace('.', '/')}/Dist.java", "package $distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }")
        put(api, "${distmarker.replace('.', '/')}/OnlyIn.java", "package $distmarker; public @interface OnlyIn { Dist value(); }")
        materials(source)
        items(source)
        layered(source)
        val marker = source.resolve("src/main/java/example/CustomRendered.java")
        val drawing = source.resolve("src/main/java/example/Layered.java")
        val clientOnly = "@$distmarker.OnlyIn($distmarker.Dist.CLIENT)"
        marker.writeText(marker.readText().replace("    void renderArmorPiece", "    $clientOnly\n    void renderArmorPiece"))
        drawing.writeText(drawing.readText().replace("    @Override\n    default void renderArmorPiece",
            "    @Override\n    $clientOnly\n    default void renderArmorPiece"))

        val result = apply(source, api)

        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val declaration = "void renderArmorPiece(java.lang.Object layer, java.lang.Object poseStack, " +
            "java.lang.Object bufferSource, LivingEntity entity, EquipmentSlot slot, int light, java.lang.Object originalModel, ItemStack stack)"
        assertContains(marker.readText(), "$declaration;")
        val targetDrawing = drawing.readText()
        assertContains(targetDrawing, "default $declaration")
        assertContains(targetDrawing, "throw new java.lang.NoSuchMethodError(")
        assertContains(targetDrawing, "ModporterClientOnly.modporterClientRenderArmorPiece(this, layer, poseStack, bufferSource, entity, slot, light, originalModel, stack)")
        assertContains(targetDrawing, "net.minecraft.client.renderer.SubmitNodeCollector bufferSource = (net.minecraft.client.renderer.SubmitNodeCollector)")
        assertContains(targetDrawing, "modporterSelf.getArmorTextureLocation(entity, slot, stack, 2)")
        assertFalse(marker.readText().contains("@$distmarker.OnlyIn"))
        assertFalse(targetDrawing.contains("@$distmarker.OnlyIn"))
    }

    @Test fun `vanilla materials with static texture overrides get per item equipment assets and project trim mixins move to layerAssetId`() {
        val (source, api) = fixture("itemassets")
        materials(source)
        items(source)
        gilded(source)
        trimMixin(source)
        put(source, "src/main/java/example/mixin/HideMixin.java", """
            package example.mixin;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(HumanoidArmorLayer.class)
            public abstract class HideMixin {
                @Inject(method = "renderArmorPiece", at = @At("HEAD"), cancellable = true)
                private void hide(PoseStack poseStack, MultiBufferSource buffer, LivingEntity entity, EquipmentSlot slot, int light, HumanoidModel<?> model, CallbackInfo ci) {
                    if (entity.getItemBySlot(slot) == null) {
                        ci.cancel();
                    }
                }
            }
        """)
        val assets = Neo2612EquipmentAssets()
        val result = apply(source, api, assets)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val registry = source.resolve("src/main/java/example/GildedItems.java").readText()
        assertContains(registry, "new GildedArmorItem($pkg.LegacyArmorMaterial.withItemAsset($pkg.LegacyArmorMaterials.GOLD, \"example\", \"gilded_helmet\"), " +
            "net.minecraft.world.item.equipment.ArmorType.HELMET")
        assertContains(registry, "withItemAsset($pkg.LegacyArmorMaterials.GOLD, \"example\", \"gilded_leggings\")")
        val outputs = assets.outputs.associate { source.relativize(it.file).toString().replace('\\', '/') to it.bytes }
        val helmet = Json.parseToJsonElement(outputs.getValue("src/main/resources/assets/example/equipment/gilded_helmet.json").decodeToString()).jsonObject.getValue("layers").jsonObject
        assertEquals(setOf("humanoid"), helmet.keys)
        assertEquals("example:gilded_helmet", helmet.getValue("humanoid").jsonArray.single().jsonObject.getValue("texture").jsonPrimitive.content)
        assertContentEquals(byteArrayOf(7, 8), outputs.getValue("src/main/resources/assets/example/textures/entity/equipment/humanoid/gilded_helmet.png"))
        val leggings = Json.parseToJsonElement(outputs.getValue("src/main/resources/assets/example/equipment/gilded_leggings.json").decodeToString()).jsonObject.getValue("layers").jsonObject
        assertEquals(setOf("humanoid_leggings"), leggings.keys)
        assertContentEquals(byteArrayOf(9), outputs.getValue("src/main/resources/assets/example/textures/entity/equipment/humanoid_leggings/gilded_leggings.png"))
        val trimPalette = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyItemAssetTrimMixin.java").readText()
        assertContains(trimPalette, "@ModifyArg(method = \"layerAssetId\"")
        assertContains(trimPalette, "return $pkg.LegacyArmorMaterial.trimPaletteAsset(asset);")
        val baby = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyBabyArmor.java").readText()
        assertContains(baby, "LegacyArmorMaterial.asset(\"example\", \"gilded_helmet\")")
        assertContains(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyArmorMaterial.java").readText(), "public static LegacyArmorMaterial withItemAsset(")
        val mixin = source.resolve("src/main/java/example/mixin/ArmorTrimMixin.java").readText()
        assertContains(mixin, "@Mixin(ArmorTrim.class)")
        assertContains(mixin, "import net.minecraft.world.item.equipment.trim.ArmorTrim;")
        assertContains(mixin, "import net.minecraft.world.item.equipment.trim.TrimMaterial;")
        assertContains(mixin, "@Inject(method = \"layerAssetId\", at = @At(\"HEAD\"), cancellable = true)")
        assertContains(mixin, "(String modporterLayerAssetPrefix, net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.EquipmentAsset> armorMaterial, CallbackInfoReturnable<")
        assertContains(mixin, "if (!\"trims/entity/humanoid_leggings\".equals(modporterLayerAssetPrefix))")
        assertContains(mixin, "if (!\"trims/entity/humanoid\".equals(modporterLayerAssetPrefix))")
        assertContains(mixin, "armorMaterial.equals(example.ModArmorMaterials.CLOTH.value().assetId())")
        assertContains(mixin, "this.material.value().assets().assetId(material).suffix()")
        assertContains(mixin, "BiFunction<Boolean, net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.EquipmentAsset>, ")
        assertFalse(mixin.contains("getColorPaletteSuffix"), mixin)
        assertFalse(mixin.contains("armortrim"), mixin)
        assertFalse(mixin.contains("import net.minecraft.world.item.ArmorMaterial;"), mixin)
        assertTrue(result.notes.any { it.text.contains("paletted_permutations source(s) name the same sprites in 26.1.2") })
        // A HEAD skip of one armour piece keeps its step; the wearer comes from the entity family's LegacyArmorWearer.
        val hide = source.resolve("src/main/java/example/mixin/HideMixin.java").readText()
        assertContains(hide, "hide(PoseStack poseStack, net.minecraft.client.renderer.SubmitNodeCollector buffer, net.minecraft.world.item.ItemStack modporterItemStack, " +
            "EquipmentSlot slot, int light, net.minecraft.client.renderer.entity.state.HumanoidRenderState model, CallbackInfo ci)")
        assertContains(hide, "net.minecraft.world.entity.LivingEntity entity = com.modporter.generated.example.v2612.client.entity.LegacyArmorWearer.current();")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyArmorWearer.java").isRegularFile())
    }

    @Test
    fun `armour piece HEAD skip accepts the canonical 6-arg 1 21 1 descriptor and normalizes it for 26 1 2`() {
        val (source, api) = fixture("hidedesc")
        materials(source)
        items(source)
        put(source, "src/main/java/example/mixin/HideDescMixin.java", """
            package example.mixin;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(HumanoidArmorLayer.class)
            public abstract class HideDescMixin {
                @Inject(
                    method = "renderArmorPiece(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;ILnet/minecraft/client/model/HumanoidModel;)V",
                    at = @At("HEAD"),
                    cancellable = true
                )
                private void hide(PoseStack poseStack, MultiBufferSource buffer, LivingEntity entity, EquipmentSlot slot, int light, HumanoidModel<?> model, CallbackInfo ci) {
                    if (entity.getItemBySlot(slot) == null) {
                        ci.cancel();
                    }
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val hide = source.resolve("src/main/java/example/mixin/HideDescMixin.java").readText()
        assertContains(hide, "method = \"renderArmorPiece\"")
        assertFalse(hide.contains("MultiBufferSource;Lnet/minecraft/world/entity/LivingEntity;"), hide)
        assertContains(hide, "hide(PoseStack poseStack, net.minecraft.client.renderer.SubmitNodeCollector buffer, net.minecraft.world.item.ItemStack modporterItemStack, " +
            "EquipmentSlot slot, int light, net.minecraft.client.renderer.entity.state.HumanoidRenderState model, CallbackInfo ci)")
        assertContains(hide, "net.minecraft.world.entity.LivingEntity entity = com.modporter.generated.example.v2612.client.entity.LegacyArmorWearer.current();")
    }

    @Test fun `generated armour registrations become 26 1 2 materials items and equipment assets`() {
        val (source, api) = fixture("accepted")
        val materials = materials(source)
        items(source)
        val assets = Neo2612EquipmentAssets()
        val result = apply(source, api, assets)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val migrated = materials.readText()
        assertContains(migrated, "public static final $pkg.LegacyArmorMaterial RUBY = new $pkg.LegacyArmorMaterial(\"example\", \"ruby\", () -> " +
            "new net.minecraft.world.item.equipment.ArmorMaterial(21, $pkg.LegacyArmorMaterial.defense(2, 7, 6, 3), 15, SoundEvents.ARMOR_EQUIP_IRON, 0.5F, 0.0F, " +
            "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", " +
            "\"modporter/repair/armor/modarmormaterials/ruby\")), $pkg.LegacyArmorMaterial.asset(\"example\", \"ruby\")), " +
            "java.util.List.of(new $pkg.LegacyArmorMaterial.Layer(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"ruby\"), \"\", false)));")
        assertContains(migrated, "new net.minecraft.world.item.equipment.ArmorMaterial(5, $pkg.LegacyArmorMaterial.defense(1, 1, 1, 1), 0,")
        assertContains(migrated, "if (!MODPORTER_MATERIALS.contains(material))")
        assertContains(migrated, "throw new java.lang.NullPointerException")
        assertContains(migrated, "return properties.durability(type.getDurability(material.value().durability()));")
        assertContains(migrated, "1.20.1's ArmorItem took its durability")
        assertFalse(migrated.contains("enum Legacy"), migrated)
        assertFalse(migrated.contains("import net.minecraft.world.item.ArmorItem;"), migrated)
        assertFalse(migrated.contains("DeferredRegister.create(Registries.ARMOR_MATERIAL"), migrated)
        val item = source.resolve("src/main/java/example/RubyArmorItem.java").readText()
        assertContains(item, "extends $pkg.LegacyArmorItem")
        assertContains(item, "RubyArmorItem($pkg.LegacyArmorMaterial material, net.minecraft.world.item.equipment.ArmorType type, Properties properties)")
        assertFalse(item.contains("getArmorTexture"), item)
        val registry = source.resolve("src/main/java/example/ModItems.java").readText()
        assertContains(registry, "net.minecraft.world.item.equipment.ArmorType.HELMET")
        assertContains(registry, "new $pkg.LegacyArmorItem(ModArmorMaterials.CLOTH")
        assertContains(registry, "DeferredHolder<Item, $pkg.LegacyArmorItem> RUBY_HELMET")
        assertFalse(registry.contains("ARMOR_MATERIALS.register(bus)"), registry)
        assertContains(registry, "holder.get() instanceof $pkg.LegacyArmorItem && (($pkg.LegacyArmorItem) holder.get()).getType() != null")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyArmorMaterial.java").isRegularFile())
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyArmorItem.java").isRegularFile())
        val tag = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/tags/item/modporter/repair/armor/modarmormaterials/ruby.json").readText())
        assertEquals(listOf("example:ruby"), tag.jsonObject.getValue("values").jsonArray.map { it.jsonPrimitive.content })
        val empty = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/tags/item/modporter/repair/armor/modarmormaterials/cloth.json").readText())
        assertTrue(empty.jsonObject.getValue("values").jsonArray.isEmpty())
        val outputs = assets.outputs.associate { source.relativize(it.file).toString().replace('\\', '/') to it.bytes }
        val ruby = Json.parseToJsonElement(outputs.getValue("src/main/resources/assets/example/equipment/ruby.json").decodeToString()).jsonObject.getValue("layers").jsonObject
        assertEquals(setOf("humanoid", "humanoid_leggings"), ruby.keys)
        assertEquals("example:ruby", ruby.getValue("humanoid").jsonArray.single().jsonObject.getValue("texture").jsonPrimitive.content)
        assertContentEquals(byteArrayOf(1, 2, 3), outputs.getValue("src/main/resources/assets/example/textures/entity/equipment/humanoid/ruby.png"))
        assertContentEquals(byteArrayOf(4, 5), outputs.getValue("src/main/resources/assets/example/textures/entity/equipment/humanoid_leggings/ruby.png"))
        val cloth = Json.parseToJsonElement(outputs.getValue("src/main/resources/assets/example/equipment/cloth.json").decodeToString()).jsonObject.getValue("layers").jsonObject
        assertEquals(setOf("humanoid"), cloth.keys)
        assertContentEquals(byteArrayOf(6), outputs.getValue("src/main/resources/assets/example/textures/entity/equipment/humanoid/cloth.png"))
        // The 1.21.1 textures stay where other code may still name them.
        assertTrue(source.resolve("src/main/resources/assets/example/textures/armor/ruby_1.png").isRegularFile())
        assertTrue(result.notes.any { it.text.contains("no humanoid_baby layer; young humanoids") })
        // Young wearers of these assets draw as in 1.21.1 through the generated client mixin.
        val mixin = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBabyArmorMixin.java").readText()
        assertContains(mixin, "@Mixin(HumanoidArmorLayer.class)")
        assertContains(mixin, "$pkg.LegacyBabyArmor.ASSETS.contains(asset)")
        val baby = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyBabyArmor.java").readText()
        assertContains(baby, "LegacyArmorMaterial.asset(\"example\", \"ruby\")")
        assertContains(baby, "LegacyArmorMaterial.asset(\"example\", \"cloth\")")
    }

    @Test fun `armour shapes without an exact transport refuse with the material or item named`() {
        val cases = listOf(
            Triple("dyeable_missing_overlay", { source: Path -> materials(source, dyeable = true); items(source, "return null;") }, "is not a project resource"),
            Triple("durability", { source: Path -> materials(source, helmetUnit = 12); items(source) }, "is not ArmorType#getDurability"),
            Triple("stack", { source: Path -> materials(source); items(source, "if (stack.getItem() == null) return null;") }, "registers no client extension"),
            Triple("wearer", { source: Path -> materials(source); items(source, "if (entity == null) return null;") }, "reads the wearer"),
            Triple("instanceof", { source: Path -> materials(source); items(source)
                put(source, "src/main/java/example/Probe.java", """
                    package example;
                    public class Probe { static Object armour(net.minecraft.world.item.ItemStack stack) { return stack.getItem() instanceof net.minecraft.world.item.ArmorItem a ? a : null; } }
                """) }, "the ArmorItem is used beyond its members"),
            Triple("material", { source: Path -> materials(source); items(source)
                put(source, "src/main/java/example/Probe.java", """
                    package example;
                    public class Probe { static Object armour(net.minecraft.world.item.ItemStack stack) { return stack.getItem() instanceof net.minecraft.world.item.ArmorItem a ? a.getMaterial() : null; } }
                """) }, "its material is used beyond a comparison"),
            Triple("holder", { source: Path -> materials(source); items(source)
                put(source, "src/main/java/example/Probe.java", """
                    package example;
                    public class Probe { static Object value(net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial> material) { return material.value(); } }
                """) }, "Holder<ArmorMaterial>#value"),
            Triple("client", { source: Path -> materials(source); items(source)
                put(source, "src/main/java/example/Probe.java", """
                    package example;
                    public class Probe implements net.neoforged.neoforge.client.extensions.common.IClientItemExtensions {
                        @Override public Object getHumanoidArmorModel(Object living, net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.EquipmentSlot slot, Object model) { return living.hashCode() > 0 ? model : model; }
                    }
                """) }, "IClientItemExtensions#getHumanoidArmorModel"),
            Triple("layertext", { source: Path -> materials(source); items(source)
                gilded(source, "return ResourceLocation.parse(String.format(Locale.ROOT, \"%s:textures/models/armor/%s_layer_%d%s.png\", textureLoc.getNamespace(), " +
                    "textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1, layer.dyeable() ? \"\" : String.format(Locale.ROOT, \"_%s\", layer)));") },
                "formats the 1.21.1 ArmorMaterial.Layer object itself"),
            Triple("trimtail", { source: Path -> materials(source); items(source); trimMixin(source, at = "TAIL") }, "is not @Inject(method = \"innerTexture\""),
            Triple("trimvanilla", { source: Path -> materials(source); items(source); trimMixin(source, compared = "net.minecraft.world.item.ArmorMaterials.GOLD") },
                "compares with no armour material of this mod"),
            Triple("layermixin", { source: Path -> materials(source); items(source)
                put(source, "src/main/java/example/mixin/LayerMixin.java", """
                    package example.mixin;
                    import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(HumanoidArmorLayer.class)
                    public abstract class LayerMixin {
                        @Inject(method = "renderArmorPiece", at = @At("HEAD"), cancellable = true)
                        private void hide(Object pose, Object buffer, Object entity, Object slot, int light, Object model, CallbackInfo ci) { ci.cancel(); }
                    }
                """) }, "injects into the 1.21.1 HumanoidArmorLayer ([renderArmorPiece]; hide does not take the 1.21.1 renderArmorPiece arguments"))
        for ((label, setup, expected) in cases) {
            val (source, api) = fixture("refused-$label")
            setup(source)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { it.contains(expected) }, "$label: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(source), label)
        }
    }

    /**
     * Create's 1.20.1 material enum as the 1.21.1 registration wraps it: int[] tables indexed by ordinal (BODY reads past the
     * end), a name built by `asResource(path).toString()`, and the repair supplier memoized through Guava's
     * `Suppliers.memoize(repairMaterial::get)` (whose receiver JavaParser parses as a TypeExpr).
     */
    @Test fun `guava memoized repair suppliers and int array tables evaluate to the 1 21 1 material`() {
        val (source, api) = fixture("memoized")
        materials(source)
        items(source)
        put(source, "src/main/java/example/ModResources.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public final class ModResources {
                public static ResourceLocation asResource(String path) {
                    return ResourceLocation.fromNamespaceAndPath(ModItems.MODID, path);
                }
            }
        """)
        val copper = put(source, "src/main/java/example/CopperArmorMaterials.java", """
            package example;
            import java.util.function.Supplier;
            import com.google.common.base.Suppliers;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.item.ArmorItem.Type;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.Ingredient;
            import java.util.EnumMap;
            import java.util.List;
            import java.util.Optional;
            import net.minecraft.core.Holder;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public final class CopperArmorMaterials {
                public static final DeferredRegister<ArmorMaterial> ARMOR_MATERIALS = DeferredRegister.create(Registries.ARMOR_MATERIAL, ModItems.MODID);
                public static final DeferredHolder<ArmorMaterial, ArmorMaterial> COPPER = register(Legacy.COPPER, () -> SoundEvents.ARMOR_EQUIP_IRON, false);
                $registration
                private static Optional<Legacy> legacy(Holder<ArmorMaterial> material) {
                    if (material.is(COPPER.getKey())) return Optional.of(Legacy.COPPER);
                    return Optional.empty();
                }

                public static Item.Properties withDurability(Item.Properties properties, Holder<ArmorMaterial> material, ArmorItem.Type type) {
                    return legacy(material).map(legacy -> properties.durability(legacy.getDurabilityForType(type))).orElse(properties);
                }

                private CopperArmorMaterials() {
                }

                enum Legacy {
                    COPPER(ModResources.asResource("copper").toString(), 7, new int[] { 2, 4, 3, 1 }, 25, () -> SoundEvents.ARMOR_EQUIP_IRON.value(), 0.0F, 0.0F,
                        () -> Ingredient.of(Items.COPPER_INGOT));

                    private static final int[] MAX_DAMAGE_ARRAY = new int[] { 11, 16, 15, 13 };
                    private final String name;
                    private final int maxDamageFactor;
                    private final int[] damageReductionAmountArray;
                    private final int enchantability;
                    private final Supplier<SoundEvent> soundEvent;
                    private final float toughness;
                    private final float knockbackResistance;
                    private final Supplier<Ingredient> repairMaterial;

                    private Legacy(String name, int maxDamageFactor, int[] damageReductionAmountArray, int enchantability,
                        Supplier<SoundEvent> soundEvent, float toughness, float knockbackResistance, Supplier<Ingredient> repairMaterial) {
                        this.name = name;
                        this.maxDamageFactor = maxDamageFactor;
                        this.damageReductionAmountArray = damageReductionAmountArray;
                        this.enchantability = enchantability;
                        this.soundEvent = soundEvent;
                        this.toughness = toughness;
                        this.knockbackResistance = knockbackResistance;
                        this.repairMaterial = Suppliers.memoize(repairMaterial::get);
                    }

                    public int getEnchantmentValue() { return this.enchantability; }
                    public SoundEvent getEquipSound() { return this.soundEvent.get(); }
                    public Ingredient getRepairIngredient() { return this.repairMaterial.get(); }
                    public String getName() { return this.name; }
                    public float getToughness() { return this.toughness; }
                    public float getKnockbackResistance() { return this.knockbackResistance; }
                    public int getDurabilityForType(Type pType) { return MAX_DAMAGE_ARRAY[pType.ordinal()] * this.maxDamageFactor; }
                    public int getDefenseForType(Type pType) { return this.damageReductionAmountArray[pType.ordinal()]; }
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val migrated = copper.readText()
        assertContains(migrated, "public static final $pkg.LegacyArmorMaterial COPPER = new $pkg.LegacyArmorMaterial(\"example\", \"copper\", () -> " +
            "new net.minecraft.world.item.equipment.ArmorMaterial(7, $pkg.LegacyArmorMaterial.defense(2, 4, 3, 1), 25, SoundEvents.ARMOR_EQUIP_IRON, 0.0F, 0.0F, " +
            "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", " +
            "\"modporter/repair/armor/copperarmormaterials/copper\")), $pkg.LegacyArmorMaterial.asset(\"example\", \"copper\"))")
        // 1.21.1 read MAX_DAMAGE_ARRAY[4] for BODY.
        assertContains(migrated, "throw new java.lang.ArrayIndexOutOfBoundsException")
        assertFalse(migrated.contains("Suppliers.memoize"), migrated)
        val tag = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/tags/item/modporter/repair/armor/copperarmormaterials/copper.json").readText())
        assertEquals(listOf("minecraft:copper_ingot"), tag.jsonObject.getValue("values").jsonArray.map { it.jsonPrimitive.content })
    }

    /** Item methods called on an ArmorItem binding (Create's LayeredArmorItem canEquip, NetheriteDivingHandler components) read the view's item. */
    @Test fun `item methods on an armour view call the view item and armour members stay refused`() {
        val (source, api) = fixture("forward")
        materials(source)
        items(source)
        put(source, "src/main/java/example/Forward.java", """
            package example;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ItemStack;
            public class Forward {
                static boolean worn(ItemStack stack, EquipmentSlot slot, LivingEntity entity) {
                    if (!(stack.getItem() instanceof ArmorItem item)) {
                        return false;
                    }
                    return item.canEquip(stack, slot, entity) && item.getEquipmentSlot() == slot;
                }
                static boolean resistant(ItemStack stack) {
                    return stack.getItem() instanceof ArmorItem armorItem && armorItem.components() != null;
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val forward = source.resolve("src/main/java/example/Forward.java").readText()
        assertContains(forward, "if (!($pkg.LegacyArmorItems.view(stack.getItem()) instanceof $pkg.LegacyArmorItems.View item))")
        assertContains(forward, "return item.item().canEquip(stack, slot, entity) && item.getEquipmentSlot() == slot;")
        assertContains(forward, "$pkg.LegacyArmorItems.view(stack.getItem()) instanceof $pkg.LegacyArmorItems.View armorItem && armorItem.item().components() != null")
        assertTrue(result.notes.any { it.text.contains("[canEquip] on the 1.21.1 ArmorItem are Item methods") }, result.notes.joinToString { it.text })

        val (refused, refusedApi) = fixture("forward-refused")
        materials(refused)
        items(refused)
        put(refused, "src/main/java/example/Forward.java", """
            package example;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ItemStack;
            public class Forward {
                static Object type(ItemStack stack) { return stack.getItem() instanceof ArmorItem armorItem ? armorItem.getType().hasTrims() : null; }
                static Object material(ItemStack stack) { return stack.getItem() instanceof ArmorItem armorItem ? armorItem.getMaterial() : null; }
            }
        """)
        val before = snapshot(refused)
        val refusal = apply(refused, refusedApi)
        assertTrue(refusal.errors.any { it.contains("its material is used beyond a comparison") }, refusal.errors.joinToString())
        assertEquals(before, snapshot(refused))
    }

    /** No string constant of the backend may start with a package the shadow jar relocates: the relocation rewrites it. */
    @Test fun `backend string constants never name relocated packages`() {
        val build = Path.of("build.gradle.kts").readText()
        val relocated = Regex("relocate\\(\"([^\"]+)\"").findAll(build).map { it.groupValues[1] }.toList()
        assertTrue(relocated.isNotEmpty(), "no relocations found in build.gradle.kts")
        val literal = Regex("\"((?:[^\"\\\\\\n]|\\\\.)*)\"")
        val offenders = Files.walk(Path.of("src/main/kotlin")).use { files -> files.filter { it.isRegularFile() && it.extension == "kt" }.toList() }.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> !line.trimStart().startsWith("import ") && !line.trimStart().startsWith("package ") }
                .flatMap { (index, line) -> literal.findAll(line).map { it.groupValues[1] }
                    .filter { text -> relocated.any { text.startsWith(it) || text.startsWith(it.replace('.', '/')) } }
                    .map { "$file:${index + 1}: \"$it\"" } }
        }
        assertTrue(offenders.isEmpty(), offenders.joinToString("\n"))
    }

    @Test fun `vanilla materials holder members armour views codecs dispensers stack textures and armour models have exact transports`() {
        val (source, api) = fixture("round2")
        materials(source)
        items(source)
        put(source, "src/main/java/example/Hooks.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.ArmorMaterials;
            import net.minecraft.world.item.ItemStack;
            public class Hooks {
                public static final Object CODEC = BuiltInRegistries.ARMOR_MATERIAL.holderByNameCodec();
                static boolean worn(ItemStack stack) {
                    if (stack.getItem() instanceof ArmorItem armorItem) {
                        Holder<ArmorMaterial> material = armorItem.getMaterial();
                        if (material.is(ArmorMaterials.LEATHER) || material.is(ArmorMaterials.GOLD)) {
                            return keep(material);
                        }
                    }
                    return stack.getItem() instanceof ArmorItem piece && piece.getMaterial().equals(ModArmorMaterials.RUBY) && piece.getEquipmentSlot() != null;
                }
                static boolean keep(Holder<ArmorMaterial> material) { return material.is(ArmorMaterials.TURTLE); }
                static int enchantment(Holder<ArmorMaterial> material) { return material.value().enchantmentValue(); }
                static boolean repairs(Holder<ArmorMaterial> material, ItemStack stack) { return material.value().repairIngredient().get().test(stack); }
                static boolean dispense(Object source, ItemStack stack) { return ArmorItem.dispenseArmor(source, stack); }
                static Object trim(net.minecraft.world.item.armortrim.ArmorTrim trim, Holder<ArmorMaterial> material) { return trim.outerTexture(material); }
            }
        """)
        put(source, "src/main/java/example/GlowArmorItem.java", """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
            public class GlowArmorItem extends ArmorItem {
                public static final Item CHEST = new GlowArmorItem(ModArmorMaterials.CLOTH, ArmorItem.Type.CHESTPLATE, new Item.Properties());
                public GlowArmorItem(Holder<ArmorMaterial> material, Type type, Properties properties) { super(material, type, properties); }
                @Override
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    return ResourceLocation.parse(stack.getItem() == null ? "example:textures/a.png" : "example:textures/b.png");
                }
                @Override
                public void initializeClient(Consumer<IClientItemExtensions> consumer) { consumer.accept(new Render()); }
                public static final class Render implements IClientItemExtensions {
                    @Override
                    public Object getHumanoidArmorModel(Object living, ItemStack stack, EquipmentSlot slot, Object model) {
                        if (slot == EquipmentSlot.LEGS) return model;
                        if (slot == EquipmentSlot.FEET) return new BrightModel();
                        return new GlowModel();
                    }
                }
                public static final class GlowModel {}
                public static class BrightModel { public void renderToBuffer() {} }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val hooks = source.resolve("src/main/java/example/Hooks.java").readText()
        assertContains(hooks, "CODEC = $pkg.LegacyArmorMaterials.CODEC;")
        assertContains(hooks, "$pkg.LegacyArmorItems.view(stack.getItem()) instanceof $pkg.LegacyArmorItems.View armorItem")
        assertContains(hooks, "$pkg.LegacyArmorMaterial material = armorItem.getMaterial();")
        assertContains(hooks, "material.is($pkg.LegacyArmorMaterials.LEATHER) || material.is($pkg.LegacyArmorMaterials.GOLD)")
        assertContains(hooks, "$pkg.LegacyArmorItems.view(stack.getItem()) instanceof $pkg.LegacyArmorItems.View piece && piece.getMaterial().equals(ModArmorMaterials.RUBY)")
        assertContains(hooks, "return material.value().enchantmentValue();")
        assertContains(hooks, "return material.repairIngredient().get().test(stack);")
        assertContains(hooks, "net.minecraft.core.dispenser.EquipmentDispenseItemBehavior.dispenseEquipment(source, stack)")
        assertContains(hooks, "trim.layerAssetId(net.minecraft.client.resources.model.EquipmentClientInfo.LayerType.HUMANOID.trimAssetPrefix(), material.value().assetId())")
        val glow = source.resolve("src/main/java/example/GlowArmorItem.java").readText()
        assertContains(glow, "getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, $pkg.LegacyArmorMaterial.Layer layer, boolean innerModel)")
        assertContains(glow, "return $pkg.LegacyArmorTextures.texture(stack, type, _default);")
        assertContains(glow, "public net.minecraft.client.model.Model getHumanoidArmorModel(net.minecraft.world.item.ItemStack stack, " +
            "net.minecraft.client.resources.model.EquipmentClientInfo.LayerType modporterLayerType, net.minecraft.client.model.Model modporterOriginal)")
        assertContains(glow, "net.minecraft.world.entity.EquipmentSlot slot = stack.get(net.minecraft.core.component.DataComponents.EQUIPPABLE).slot();")
        assertContains(glow, "return modporterOriginal;")
        assertContains(glow, "return com.modporter.generated.example.v2612.client.entity.LegacyArmorModelAdapter.of(new GlowModel(), modporterOriginal, slot);")
        // A model with its own renderToBuffer is drawn by that method at draw time.
        assertContains(glow, "return com.modporter.generated.example.v2612.client.entity.LegacyArmorModelAdapter.drawing(new BrightModel(), modporterOriginal, slot);")
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/items")
        val vanilla = generated.resolve("LegacyArmorMaterials.java").readText()
        assertContains(vanilla, "BY_ID.put(Identifier.fromNamespaceAndPath(\"example\", \"ruby\"), example.ModArmorMaterials.RUBY);")
        assertContains(vanilla, "public static final LegacyArmorMaterial TURTLE = vanilla(\"turtle\", () -> ArmorMaterials.TURTLE_SCUTE);")
        assertContains(generated.resolve("LegacyArmorItems.java").readText(), "\"example\".equals(BuiltInRegistries.ITEM.getKey(item).getNamespace())")
        assertTrue(generated.resolve("LegacyArmorTextures.java").isRegularFile())
        assertTrue(result.notes.any { it.text.contains("EquipmentDispenseItemBehavior.dispenseEquipment") })
        assertTrue(result.notes.any { it.text.contains("LegacyArmorItems.view") })
    }

    @Test fun `native 1_21_1 DeferredRegister armor materials recursive armor models and foreign-safe equipSound and getKey transport cleanly`() {
        val (source, api) = fixture("native-1211-armor")
        put(source, "src/main/resources/assets/example/textures/models/armor/pelt_layer_1.png", "p1")
        put(source, "src/main/resources/assets/example/textures/models/armor/pelt_layer_2.png", "p2")
        put(source, "src/main/java/example/ModArmorMaterials.java", """
            package example;
            import java.util.EnumMap;
            import java.util.List;
            import net.minecraft.Util;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModArmorMaterials {
                public static final DeferredRegister<ArmorMaterial> ARMOR_MATERIALS = DeferredRegister.create(Registries.ARMOR_MATERIAL, "example");
                public static final DeferredHolder<ArmorMaterial, ArmorMaterial> PELT = ARMOR_MATERIALS.register("pelt", () -> new ArmorMaterial(
                    Util.make(new EnumMap<>(ArmorItem.Type.class), map -> {
                        map.put(ArmorItem.Type.HELMET, 2);
                        map.put(ArmorItem.Type.CHESTPLATE, 5);
                        map.put(ArmorItem.Type.LEGGINGS, 4);
                        map.put(ArmorItem.Type.BOOTS, 1);
                    }), 15, SoundEvents.ARMOR_EQUIP_IRON, () -> Ingredient.of(Items.COPPER_INGOT),
                    List.of(new ArmorMaterial.Layer(ResourceLocation.fromNamespaceAndPath("example", "pelt"))),
                    1.0F, 0.0F));
            }
        """)
        put(source, "src/main/java/example/Init.java", """
            package example;
            public class Init {
                public static void init(Object bus) { ModArmorMaterials.ARMOR_MATERIALS.register(bus); }
            }
        """)
        put(source, "src/main/java/example/Models.java", """
            package example;
            public class Models {
                public static class PeltModel {}
                public static PeltModel HELMET_MODEL = null;
                public static PeltModel CHEST_MODEL = null;
                public static void init() {
                    HELMET_MODEL = new PeltModel();
                    CHEST_MODEL = new PeltModel();
                }
                public static Object pick(net.minecraft.world.entity.EquipmentSlot slot) {
                    return switch (slot) {
                        case HEAD -> HELMET_MODEL;
                        case CHEST -> {
                            PeltModel m = CHEST_MODEL;
                            yield m;
                        }
                        default -> null;
                    };
                }
            }
        """)
        put(source, "src/main/java/example/PeltArmorItem.java", """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.core.Holder;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
            public class PeltArmorItem extends ArmorItem {
                public PeltArmorItem(Holder<ArmorMaterial> material, Type type, Item.Properties properties) { super(material, type, properties); }
                @Override public void initializeClient(Consumer<IClientItemExtensions> consumer) {
                    consumer.accept(new IClientItemExtensions() {
                        @Override public Object getHumanoidArmorModel(Object living, ItemStack stack, EquipmentSlot slot, Object model) {
                            return Models.pick(slot);
                        }
                    });
                }
            }
        """)
        put(source, "src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModItems {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "example");
                public static final DeferredHolder<Item, Item> HELM = ITEMS.register("pelt_helmet", () -> new PeltArmorItem(ModArmorMaterials.PELT, ArmorItem.Type.HELMET, new Item.Properties()));
                public static final DeferredHolder<Item, Item> LEGS = ITEMS.register("pelt_leggings", () -> new PeltArmorItem(ModArmorMaterials.PELT, ArmorItem.Type.LEGGINGS, new Item.Properties()));
                public static Object inspectSound(ItemStack stack) {
                    if (stack.getItem() instanceof ArmorItem armor) return armor.getMaterial().value().equipSound();
                    return null;
                }
                public static String inspectKey(Item item) {
                    return item instanceof ArmorItem armor ? armor.getMaterial().getKey().location().toString() : "";
                }
            }
        """)
        val assets = Neo2612EquipmentAssets()
        val result = apply(source, api, assets)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val matText = source.resolve("src/main/java/example/ModArmorMaterials.java").readText()
        assertContains(matText, "public static final $pkg.LegacyArmorMaterial PELT = new $pkg.LegacyArmorMaterial(\"example\", \"pelt\"")
        assertFalse(matText.contains("ARMOR_MATERIALS"), matText)
        assertFalse(source.resolve("src/main/java/example/Init.java").readText().contains("ARMOR_MATERIALS"))
        val peltText = source.resolve("src/main/java/example/PeltArmorItem.java").readText()
        assertContains(peltText, "LegacyArmorModelAdapter.ofOrOriginal(Models.pick(slot), modporterOriginal, slot)")
        val itemsText = source.resolve("src/main/java/example/ModItems.java").readText()
        assertContains(itemsText, "armor.getMaterial().equipSound()")
        assertContains(itemsText, "armor.getMaterial().getKey()")
        assertTrue(assets.outputs.any { it.file.toString().replace('\\', '/').endsWith("assets/example/equipment/pelt.json") })

        // Negative: non-constant dyeable flag refuses without mutating.
        val (bad, badApi) = fixture("native-1211-bad-layer")
        put(bad, "src/main/java/example/BadMaterials.java", """
            package example;
            import java.util.EnumMap;
            import java.util.List;
            import net.minecraft.Util;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class BadMaterials {
                public static final DeferredRegister<ArmorMaterial> ARMOR_MATERIALS = DeferredRegister.create(Registries.ARMOR_MATERIAL, "example");
                public static final DeferredHolder<ArmorMaterial, ArmorMaterial> DYED = ARMOR_MATERIALS.register("dyed", () -> new ArmorMaterial(
                    Util.make(new EnumMap<>(ArmorItem.Type.class), map -> { map.put(ArmorItem.Type.HELMET, 1); }),
                    10, SoundEvents.ARMOR_EQUIP_IRON, () -> Ingredient.of(Items.COPPER_INGOT),
                    List.of(new ArmorMaterial.Layer(ResourceLocation.fromNamespaceAndPath("example", "dyed"), "", Boolean.getBoolean("example.dyed"))), 0F, 0F));
            }
        """)
        val badRes = apply(bad, badApi)
        assertTrue(badRes.errors.any { it.contains("dyeable flag is not a boolean constant") }, badRes.errors.joinToString())
    }

    @Test fun `bare ArmorMaterial value transport registry getKey trim overrides and non-mixin annotation ClassExpr work and still fail closed on Object escape`() {
        val (source, api) = fixture("bare-armor-material")
        put(source, "src/main/java/example/Meta.java", "package example; public @interface Meta { Class<?> value(); }")
        put(source, "src/main/java/example/Lookup.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.world.item.ArmorMaterial;
            public class Lookup {
                public static Holder<ArmorMaterial> holderOrThrow(Object registry, ArmorMaterial material) { return null; }
            }
        """)
        put(source, "src/main/java/example/Expand.java", """
            package example;
            import java.util.HashMap;
            import java.util.Map;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.ArmorMaterials;
            import net.minecraft.world.item.armortrim.ArmorTrim;
            import net.minecraft.world.item.armortrim.TrimMaterial;
            @Meta(ArmorMaterial.class)
            public class Expand {
                @Meta(ArmorItem.class)
                public static ArmorMaterial unwrap(ArmorItem item) { return item.getMaterial().value(); }
                @Meta(ArmorMaterials.class)
                public static int stats(ArmorMaterial m, ArmorItem.Type t) {
                    return m.getDefense(t) + m.enchantmentValue() + (int) m.toughness() + (int) m.knockbackResistance()
                        + (m.equipSound() != null && m.repairIngredient() != null ? 1 : 0);
                }
                public static ResourceLocation id(ArmorMaterial m) { return BuiltInRegistries.ARMOR_MATERIAL.getKey(m); }
                public static ResourceLocation inner(ArmorTrim trim, ArmorMaterial m) {
                    return trim.innerTexture(Lookup.holderOrThrow(Registries.ARMOR_MATERIAL, m));
                }
                public static Map<ArmorMaterial, String> overrides(TrimMaterial trim) {
                    Map<ArmorMaterial, String> out = new HashMap<>();
                    trim.overrideArmorMaterials().forEach((h, s) -> out.put(h.value(), s));
                    return out;
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val expand = source.resolve("src/main/java/example/Expand.java").readText()
        assertContains(expand, "@Meta($pkg.LegacyArmorMaterial.class)")
        assertContains(expand, "@Meta($pkg.LegacyArmorItem.class)")
        assertContains(expand, "@Meta($pkg.LegacyArmorMaterials.class)")
        assertContains(expand, "public static $pkg.LegacyArmorMaterial unwrap($pkg.LegacyArmorItem item)")
        assertContains(expand, "return item.getMaterial();")
        assertContains(expand, "$pkg.LegacyArmorMaterials.getKey(m)")
        assertContains(expand, "trim.layerAssetId(net.minecraft.client.resources.model.EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS.trimAssetPrefix(), java.util.Objects.requireNonNull(m).value().assetId())")
        assertContains(expand, "$pkg.LegacyArmorMaterials.overrideArmorMaterials(trim)")
        assertContains(expand, "out.put(h, s)")
        assertTrue(source.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyArmorMaterial.java").isRegularFile())
        assertTrue(source.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyArmorMaterials.java").isRegularFile())
    }

    @Test fun `standalone multi-layer dyeable armor, casts, classPredicate, AnimalArmorItem, ArmorTrim accessor, and EquipmentLayerRenderer glint mixin transport cleanly`() {
        val (source, api) = fixture("standalone-dyeable-animal-glint")
        put(api, "net/minecraft/world/item/AnimalArmorItem.java", """
            package net.minecraft.world.item;
            import net.minecraft.resources.ResourceLocation;
            public class AnimalArmorItem extends ArmorItem {
                public enum BodyType { EQUESTRIAN, CANINE }
                public BodyType getBodyType() { return BodyType.CANINE; }
                public ResourceLocation getOverlayTexture() { return null; }
            }
        """)
        put(api, "net/minecraft/core/component/DataComponents.java", """
            package net.minecraft.core.component;
            public class DataComponents {
                public static final Object TRIM = new Object();
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public boolean isEmpty() { return false; }
                public Item getItem() { return null; }
                public <T> T get(Object key) { return null; }
            }
        """)
        put(api, "net/minecraft/client/renderer/RenderType.java", """
            package net.minecraft.client.renderer;
            public class RenderType {
                public static RenderType armorEntityGlint() { return null; }
            }
        """)
        put(api, "net/minecraft/client/model/HumanoidModel.java", "package net.minecraft.client.model; public class HumanoidModel<T> {}")
        put(api, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }")
        put(api, "org/spongepowered/asm/mixin/injection/Group.java", "package org.spongepowered.asm.mixin.injection; public @interface Group { String name(); int min() default 0; int max() default -1; }")
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> {}")
        put(api, "com/llamalad7/mixinextras/injector/ModifyExpressionValue.java", "package com.llamalad7.mixinextras.injector; public @interface ModifyExpressionValue { String method(); org.spongepowered.asm.mixin.injection.At at(); }")
        put(source, "src/main/resources/assets/example/textures/misc/pack_worn.png", "base")
        put(source, "src/main/resources/assets/example/textures/misc/pack_worn_overlay.png", "over")
        put(source, "src/main/java/example/Helper.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public class Helper {
                public static final String MOD_ID = "example";
                public static ResourceLocation res(String path) { return ResourceLocation.fromNamespaceAndPath(MOD_ID, path); }
                public static void registerDynamic(Object val, String path, Object reg) {}
            }
        """)
        put(source, "src/main/java/example/PackItem.java", """
            package example;
            import java.util.EnumMap;
            import java.util.List;
            import net.minecraft.Util;
            import net.minecraft.core.Holder;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.crafting.Ingredient;
            public class PackItem extends ArmorItem {
                private static final ResourceLocation BASE_TEX = Helper.res("textures/misc/pack_worn.png");
                private static final ResourceLocation OVER_TEX = Helper.res("textures/misc/pack_worn_overlay.png");
                public static final ArmorMaterial PACK_MATERIAL = new ArmorMaterial(
                    Util.make(new EnumMap<>(ArmorItem.Type.class), map -> {
                        map.put(ArmorItem.Type.CHESTPLATE, 2);
                        map.put(ArmorItem.Type.BODY, 0);
                    }),
                    0, SoundEvents.ARMOR_EQUIP_IRON, () -> Ingredient.of(Items.COPPER_INGOT),
                    List.of(
                        new ArmorMaterial.Layer(Helper.res("pack"), "", true),
                        new ArmorMaterial.Layer(Helper.res("pack"), "_overlay", false)
                    ), 0F, 0F);
                public PackItem() {
                    super(Holder.direct(PACK_MATERIAL), Type.CHESTPLATE, new Item.Properties());
                    Helper.registerDynamic(PACK_MATERIAL, "pack", Registries.ARMOR_MATERIAL);
                }
                @Override
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    return layer != null && layer.texture(innerModel).getPath().contains("overlay") ? OVER_TEX : BASE_TEX;
                }
                public static PackItem create() { return new PackItem(); }
            }
        """)
        put(source, "src/main/java/example/Sorter.java", """
            package example;
            import java.util.function.Predicate;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.AnimalArmorItem;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.resources.ResourceLocation;
            public class Sorter {
                private static Predicate<ItemStack> classPredicate(Class<? extends Item> clazz) {
                    return (ItemStack s) -> !s.isEmpty() && clazz.isInstance(s.getItem());
                }
                public static final Predicate<ItemStack> IS_ARMOR = classPredicate(ArmorItem.class);
                public static int compareArmor(ItemStack s1, ItemStack s2) {
                    ArmorItem a1 = (ArmorItem) s1.getItem();
                    ArmorItem a2 = (ArmorItem) s2.getItem();
                    EquipmentSlot slot1 = a1.getEquipmentSlot();
                    EquipmentSlot slot2 = a2.getEquipmentSlot();
                    if (slot1 == slot2) return a2.getMaterial().value().getDefense(a2.getType()) - a1.getMaterial().value().getDefense(a1.getType());
                    return 0;
                }
                public static ResourceLocation checkAnimal(ItemStack stack) {
                    if (stack.getItem() instanceof AnimalArmorItem armor && armor.getBodyType() == AnimalArmorItem.BodyType.CANINE) {
                        return overlayOf(armor);
                    }
                    return null;
                }
                private static ResourceLocation overlayOf(AnimalArmorItem armorItem) {
                    return armorItem.getOverlayTexture();
                }
            }
        """)
        put(source, "src/main/java/example/mixin/AccessorTrim.java", """
            package example.mixin;
            import net.minecraft.world.item.armortrim.ArmorTrim;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(ArmorTrim.class)
            public interface AccessorTrim {
                @Accessor static Object getUPGRADE_TITLE() { throw new UnsupportedOperationException(); }
                @Accessor("showInTooltip") boolean showInTooltip();
            }
        """)
        put(source, "src/main/java/example/TrimTooltips.java", """
            package example;
            import example.mixin.AccessorTrim;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.armortrim.ArmorTrim;
            public class TrimTooltips {
                public static boolean shown(ItemStack stack) {
                    ArmorTrim trim = stack.get(DataComponents.TRIM);
                    return trim != null && ((AccessorTrim) trim).showInTooltip();
                }
            }
        """)
        put(source, "src/main/java/example/mixin/ArmorGlintMixin.java", """
            package example.mixin;
            import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Group;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(HumanoidArmorLayer.class)
            public class ArmorGlintMixin<T extends LivingEntity, M extends HumanoidModel<T>, A extends HumanoidModel<T>> {
                @Inject(method = "getArmorModelHook", at = @At("HEAD"), remap = false)
                private void capture(T entity, ItemStack itemStack, EquipmentSlot slot, A model, CallbackInfoReturnable<A> cir) {
                    example.GlintState.set(itemStack);
                }
                @Group(name = "glint_group", min = 1, max = 1)
                @ModifyExpressionValue(method = "renderGlint(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/model/Model;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderType;armorEntityGlint()Lnet/minecraft/client/renderer/RenderType;"))
                private RenderType glintVanilla(RenderType prev) { return example.GlintState.get(); }
                @Group(name = "glint_group")
                @ModifyExpressionValue(method = "renderGlint(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/model/HumanoidModel;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderType;armorEntityGlint()Lnet/minecraft/client/renderer/RenderType;"))
                private RenderType glintAlt(RenderType prev) { return example.GlintState.get(); }
            }
        """)
        put(source, "src/main/java/example/GlintState.java", """
            package example;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.item.ItemStack;
            public class GlintState {
                public static void set(ItemStack s) {}
                public static RenderType get() { return null; }
            }
        """)
        val assets = Neo2612EquipmentAssets()
        val result = apply(source, api, assets)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.items"
        val packText = source.resolve("src/main/java/example/PackItem.java").readText()
        assertContains(packText, "public static final $pkg.LegacyArmorMaterial PACK_MATERIAL =")
        assertContains(packText, "super(PACK_MATERIAL,")
        assertFalse(packText.contains("Registries.ARMOR_MATERIAL"), packText)
        assertFalse(packText.contains("getArmorTexture("), packText)
        val equipJson = assets.outputs.single { it.file.toString().replace('\\', '/').endsWith("assets/example/equipment/pack.json") }.bytes.decodeToString()
        assertContains(equipJson, "\"color_when_undyed\": -6265536")
        assertContains(equipJson, "\"texture\": \"example:pack\"")
        assertContains(equipJson, "\"texture\": \"example:pack_overlay\"")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyDyeableArmorMixin.java").isRegularFile())
        val sorterText = source.resolve("src/main/java/example/Sorter.java").readText()
        assertContains(sorterText, "$pkg.LegacyArmorItems.view(modporterStack.getItem()) != null")
        assertContains(sorterText, "$pkg.LegacyArmorItems.View a1 = $pkg.LegacyArmorItems.requireView(s1.getItem())")
        assertContains(sorterText, "a2.getMaterial().getDefense(a2.getType())")
        assertContains(sorterText, "$pkg.LegacyArmorItems.animalView(stack.getItem()) instanceof $pkg.LegacyArmorItems.AnimalView armor")
        assertContains(sorterText, "$pkg.LegacyArmorItems.BodyType.CANINE")
        assertContains(sorterText, "private static Identifier overlayOf($pkg.LegacyArmorItems.AnimalView armorItem)")
        val accessorText = source.resolve("src/main/java/example/mixin/AccessorTrim.java").readText()
        assertContains(accessorText, "import net.minecraft.world.item.equipment.trim.ArmorTrim;")
        assertContains(accessorText, "getUPGRADE_TITLE")
        assertFalse(accessorText.contains("showInTooltip"), accessorText)
        val tooltipsText = source.resolve("src/main/java/example/TrimTooltips.java").readText()
        assertContains(tooltipsText, "TooltipDisplay.DEFAULT).shows(net.minecraft.core.component.DataComponents.TRIM)")
        val glintText = source.resolve("src/main/java/example/mixin/ArmorGlintMixin.java").readText()
        assertContains(glintText, "@Mixin(net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer.class)")
        assertContains(glintText, "RenderTypes;armorEntityGlint()Lnet/minecraft/client/renderer/rendertype/RenderType;")
        assertFalse(glintText.contains("glintAlt"), glintText)

        // Negative: ArmorTrim accessor targeting nonexistent 26.1.2 field refuses fail-closed.
        val (badTrim, badTrimApi) = fixture("bad-trim-accessor")
        put(badTrimApi, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }")
        put(badTrim, "src/main/java/example/mixin/BadAccessorTrim.java", """
            package example.mixin;
            import net.minecraft.world.item.armortrim.ArmorTrim;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(ArmorTrim.class)
            public interface BadAccessorTrim {
                @Accessor("innerTexture") Object getInnerTexture();
            }
        """)
        val badTrimRes = apply(badTrim, badTrimApi)
        assertTrue(badTrimRes.errors.any { it.contains("no 26.1.2 ArmorTrim counterpart") }, badTrimRes.errors.joinToString())

        // Negative: non-private AnimalArmorItem parameter refuses fail-closed.
        val (badAnimal, badAnimalApi) = fixture("bad-animal-param")
        put(badAnimalApi, "net/minecraft/world/item/AnimalArmorItem.java", "package net.minecraft.world.item; public class AnimalArmorItem extends ArmorItem {}")
        put(badAnimal, "src/main/java/example/PublicAnimal.java", """
            package example;
            import net.minecraft.world.item.AnimalArmorItem;
            public class PublicAnimal {
                public static void accept(AnimalArmorItem item) {}
            }
        """)
        val badAnimalRes = apply(badAnimal, badAnimalApi)
        assertTrue(badAnimalRes.errors.any { it.contains("non-private") }, badAnimalRes.errors.joinToString())
    }

    @Test fun `instance wrapper armor materials, armor repair dispatch, fluent model mutators, unwrapKey and disjoint block casts`() {
        val (source, api) = fixture("wrapper-armor-full")
        put(api, "net/minecraft/world/item/ArmorItem.java", """
            package net.minecraft.world.item;
            public class ArmorItem extends Item {
                public ArmorItem(net.minecraft.core.Holder<ArmorMaterial> material, ArmorItem.Type type, Item.Properties properties) { super(properties); }
                public net.minecraft.core.Holder<ArmorMaterial> getMaterial() { return null; }
                public ArmorItem.Type getType() { return null; }
                public net.minecraft.world.entity.EquipmentSlot getEquipmentSlot() { return null; }
                public boolean isValidRepairItem(ItemStack toRepair, ItemStack repair) { return false; }
                public static boolean dispenseArmor(Object source, ItemStack stack) { return false; }
                public static enum Type { HELMET, CHESTPLATE, LEGGINGS, BOOTS, BODY; public boolean hasTrims() { return true; } }
            }
        """)
        put(source, "src/main/resources/assets/example/textures/armor/runner_boots.png", "png-runner")
        put(source, "src/main/resources/assets/example/textures/armor/glider_wings.png", "png-glider")
        put(source, "src/main/java/example/ExampleMod.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public class ExampleMod {
                public static final String MODID = "example";
                public ExampleMod(Object bus) {
                    WrapperMaterial.ARMOR_MATERIALS.register(bus);
                }
                public static ResourceLocation prefix(String path) {
                    return ResourceLocation.fromNamespaceAndPath(MODID, path);
                }
            }
        """)
        put(source, "src/main/java/example/WrapperMaterial.java", """
            package example;
            import net.minecraft.Util;
            import net.minecraft.core.Holder;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import java.util.EnumMap;
            import java.util.List;
            import java.util.function.Supplier;
            public class WrapperMaterial {
                public static final DeferredRegister<ArmorMaterial> ARMOR_MATERIALS = DeferredRegister.create(Registries.ARMOR_MATERIAL, ExampleMod.MODID);
                protected static final int[] MAX_DAMAGE = new int[]{13, 15, 16, 11};
                private final String name;
                private final int durability;
                private final int[] defense;
                private final int enchantability;
                private final Holder<SoundEvent> sound;
                private final float toughness;
                private Supplier<Ingredient> ingredient = () -> Ingredient.EMPTY;
                public float knockback = 0.0F;
                private Holder<ArmorMaterial> holder;
                public WrapperMaterial(String name, int durability, int[] defense, int enchantability, Holder<SoundEvent> sound, float toughness) {
                    this.name = name;
                    this.durability = durability;
                    this.defense = defense;
                    this.enchantability = enchantability;
                    this.sound = sound;
                    this.toughness = toughness;
                    this.knockback = 0;
                    registerMaterial();
                }
                private void registerMaterial() {
                    this.holder = ARMOR_MATERIALS.register(this.name, () -> {
                        EnumMap<ArmorItem.Type, Integer> map = Util.make(new EnumMap<>(ArmorItem.Type.class), m -> {
                            m.put(ArmorItem.Type.BOOTS, this.defense[3]);
                            m.put(ArmorItem.Type.LEGGINGS, this.defense[2]);
                            m.put(ArmorItem.Type.CHESTPLATE, this.defense[1]);
                            m.put(ArmorItem.Type.HELMET, this.defense[0]);
                            m.put(ArmorItem.Type.BODY, this.defense[1]);
                        });
                        return new ArmorMaterial(map, this.enchantability, this.sound, this.ingredient,
                            List.of(new ArmorMaterial.Layer(ExampleMod.prefix(this.name))), this.toughness, this.knockback);
                    });
                }
                public int getDurabilityForType(ArmorItem.Type type) { return MAX_DAMAGE[type.ordinal()] * this.durability; }
                public void setRepairMaterial(Ingredient ingredient) { this.ingredient = () -> ingredient; }
                public Holder<ArmorMaterial> getHolder() { return holder; }
            }
        """)
        put(source, "src/main/java/example/ModArmorItem.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class ModArmorItem extends ArmorItem {
                private final WrapperMaterial mat;
                public ModArmorItem(WrapperMaterial mat, ArmorItem.Type slot) {
                    super(mat.getHolder(), slot, new Item.Properties().durability(mat.getDurabilityForType(slot)));
                    this.mat = mat;
                }
                @Override
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    if (this.mat == ModItems.RUNNER_MAT) {
                        return ResourceLocation.parse("example:textures/armor/runner_boots.png");
                    }
                    return super.getArmorTexture(stack, entity, slot, layer, innerModel);
                }
            }
        """)
        put(source, "src/main/java/example/GliderArmorItem.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class GliderArmorItem extends ArmorItem {
                public GliderArmorItem(Item.Properties props, Holder<ArmorMaterial> mat) {
                    super(mat, Type.CHESTPLATE, props);
                }
                @Override
                public boolean isValidRepairItem(ItemStack toRepair, ItemStack repair) {
                    return repair.getItem() == ModItems.FEATHER.get() || super.isValidRepairItem(toRepair, repair);
                }
                @Override
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    return ExampleMod.prefix("textures/armor/glider_wings.png");
                }
            }
        """)
        put(source, "src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModItems {
                public static final WrapperMaterial RUNNER_MAT = new WrapperMaterial("runner", 18, new int[]{3, 3, 3, 3}, 20, SoundEvents.ARMOR_EQUIP_IRON, 0);
                public static final WrapperMaterial GLIDER_MAT = new WrapperMaterial("glider", 9, new int[]{3, 3, 3, 3}, 5, SoundEvents.ARMOR_EQUIP_IRON, 0);
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, ExampleMod.MODID);
                public static final DeferredHolder<Item, Item> FEATHER = ITEMS.register("feather", () -> new Item(new Item.Properties()));
                public static final DeferredHolder<Item, Item> RUNNER_BOOTS = ITEMS.register("runner_boots", () -> new ModArmorItem(RUNNER_MAT, ArmorItem.Type.BOOTS));
                public static final DeferredHolder<Item, Item> GLIDER = ITEMS.register("glider", () -> new GliderArmorItem(new Item.Properties().durability(400), GLIDER_MAT.getHolder()));
                public static void init() {
                    RUNNER_MAT.setRepairMaterial(Ingredient.of(FEATHER.get()));
                }
            }
        """)
        put(source, "src/main/java/example/AnimatedModel.java", """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            public class AnimatedModel extends HumanoidModel<LivingEntity> {
                public AnimatedModel() {}
                public AnimatedModel withAnimations(LivingEntity entity) {
                    return this;
                }
            }
        """)
        put(source, "src/main/java/example/CustomProps.java", """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
            public class CustomProps implements IClientItemExtensions {
                public static AnimatedModel MODEL;
                public static void init() { MODEL = new AnimatedModel(); }
                @Override
                public HumanoidModel<?> getHumanoidArmorModel(LivingEntity entityLiving, ItemStack itemStack, EquipmentSlot armorSlot, HumanoidModel<?> _default) {
                    if (itemStack.getItem() == ModItems.GLIDER.get()) {
                        return MODEL.withAnimations(entityLiving);
                    }
                    return _default;
                }
            }
        """)
        put(source, "src/main/java/example/ArmorLayerHelper.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ItemStack;
            public class ArmorLayerHelper {
                public static ResourceLocation keyLoc(ItemStack stack) {
                    ArmorItem item = (ArmorItem) stack.getItem();
                    return item.getMaterial().unwrapKey().get().location();
                }
                public static boolean checkDisjoint(ItemStack head, ItemStack chest) {
                    {
                        if (head.getItem() instanceof ArmorItem) {
                            ArmorItem armor = (ArmorItem) head.getItem();
                            if (armor.getEquipmentSlot() == EquipmentSlot.HEAD) return true;
                        }
                    }
                    {
                        if (chest.getItem() instanceof ArmorItem) {
                            ArmorItem armor = (ArmorItem) chest.getItem();
                            if (armor.getEquipmentSlot() == EquipmentSlot.CHEST) return true;
                        }
                    }
                    return false;
                }
            }
        """)
        val assets = Neo2612EquipmentAssets()
        val result = apply(source, api, assets)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val pkg = "com.modporter.generated.example.v2612.items"
        val wrapperText = source.resolve("src/main/java/example/WrapperMaterial.java").readText()
        assertFalse(wrapperText.contains("ARMOR_MATERIALS"), wrapperText)
        assertFalse(wrapperText.contains("registerMaterial"), wrapperText)
        assertContains(wrapperText, "modporter\$withLegacyHolder($pkg.LegacyArmorMaterial")
        assertContains(wrapperText, "public $pkg.LegacyArmorMaterial getHolder()")
        assertContains(wrapperText, "net.minecraft.world.item.equipment.ArmorType type")

        val modText = source.resolve("src/main/java/example/ExampleMod.java").readText()
        assertFalse(modText.contains("ARMOR_MATERIALS.register"), modText)

        val itemsText = source.resolve("src/main/java/example/ModItems.java").readText()
        assertContains(itemsText, "modporter\$withLegacyHolder(new $pkg.LegacyArmorMaterial(\"example\", \"runner\"")
        assertContains(itemsText, "modporter\$withLegacyHolder(new $pkg.LegacyArmorMaterial(\"example\", \"glider\"")

        val armorItemText = source.resolve("src/main/java/example/ModArmorItem.java").readText()
        assertFalse(armorItemText.contains("getArmorTexture("), armorItemText)

        val gliderText = source.resolve("src/main/java/example/GliderArmorItem.java").readText()
        assertContains(gliderText, "super.modporterArmorRepairs(repair)")
        val predicatesText = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyRepairPredicates.java").readText()
        assertContains(predicatesText, "if (item instanceof example.GliderArmorItem source)")

        val propsText = source.resolve("src/main/java/example/CustomProps.java").readText()
        assertContains(propsText, "LegacyArmorModelAdapter.of(MODEL.withAnimations(entityLiving), modporterOriginal, armorSlot)")

        val layerText = source.resolve("src/main/java/example/ArmorLayerHelper.java").readText()
        assertContains(layerText, "$pkg.LegacyArmorItems.View item = $pkg.LegacyArmorItems.requireView(stack.getItem())")
        assertContains(layerText, "$pkg.LegacyArmorItems.View armor = $pkg.LegacyArmorItems.requireView(head.getItem())")
        assertContains(layerText, "$pkg.LegacyArmorItems.View armor = $pkg.LegacyArmorItems.requireView(chest.getItem())")

        val runnerEquip = assets.outputs.single { it.file.toString().replace('\\', '/').endsWith("assets/example/equipment/runner.json") }.bytes.decodeToString()
        assertContains(runnerEquip, "\"texture\": \"example:runner\"")
        val gliderEquip = assets.outputs.single { it.file.toString().replace('\\', '/').endsWith("assets/example/equipment/glider.json") }.bytes.decodeToString()
        assertContains(gliderEquip, "\"texture\": \"example:glider\"")

        val legacyMaterialsText = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyArmorMaterials.java").readText()
        assertContains(legacyMaterialsText, "example.ModItems.RUNNER_MAT.getHolder()")

        // Negative 1: dynamic construction of an instance-wrapper armor material fails closed.
        val (badDyn, badDynApi) = fixture("bad-wrapper-dynamic")
        put(badDyn, "src/main/java/example/DynWrapper.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import java.util.List;
            import java.util.Map;
            public class DynWrapper {
                public static final DeferredRegister<ArmorMaterial> REG = DeferredRegister.create(Registries.ARMOR_MATERIAL, "example");
                private Holder<ArmorMaterial> holder;
                public DynWrapper(String name, Holder<SoundEvent> sound) {
                    this.holder = REG.register(name, () -> new ArmorMaterial(Map.of(), 10, sound, () -> Ingredient.EMPTY, List.of(), 0F, 0F));
                }
                public Holder<ArmorMaterial> getHolder() { return holder; }
                public static DynWrapper make(String n, Holder<SoundEvent> s) { return new DynWrapper(n, s); }
            }
        """)
        val badDynRes = apply(badDyn, badDynApi)
        assertTrue(badDynRes.errors.any { it.contains("outside a static final field initializer") }, badDynRes.errors.joinToString())

        // Negative 2: instance method returning unproven model field in getHumanoidArmorModel fails closed.
        val (badModel, badModelApi) = fixture("bad-fluent-model")
        put(badModel, "src/main/java/example/BadModel.java", """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            public class BadModel extends HumanoidModel<LivingEntity> {
                public HumanoidModel<?> other;
                public HumanoidModel<?> pick() { return this.other; }
            }
        """)
        put(badModel, "src/main/java/example/BadProps.java", """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
            public class BadProps implements IClientItemExtensions {
                public static BadModel MODEL = new BadModel();
                @Override
                public HumanoidModel<?> getHumanoidArmorModel(LivingEntity entity, ItemStack stack, EquipmentSlot slot, HumanoidModel<?> _default) {
                    return MODEL.pick();
                }
            }
        """)
        val badModelRes = apply(badModel, badModelApi)
        assertTrue(badModelRes.errors.any { it.contains("may be the 1.21.1 default model") }, badModelRes.errors.joinToString())

        // Negative 3: non-public ArmorItem#isValidRepairItem still refuses fail-closed.
        val (badRepair, badRepairApi) = fixture("bad-armor-repair")
        put(badRepair, "src/main/java/example/BadRepairArmor.java", """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.world.item.ArmorItem;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class BadRepairArmor extends ArmorItem {
                public BadRepairArmor(Holder<ArmorMaterial> mat, Type type, Item.Properties props) { super(mat, type, props); }
                protected boolean isValidRepairItem(ItemStack a, ItemStack b) { return false; }
            }
        """)
        val badRepairRes = apply(badRepair, badRepairApi)
        assertTrue(badRepairRes.errors.any { it.contains("isValidRepairItem") }, badRepairRes.errors.joinToString())
    }
}
