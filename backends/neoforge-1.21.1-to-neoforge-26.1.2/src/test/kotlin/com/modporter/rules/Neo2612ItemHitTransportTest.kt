package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ItemHitTransport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612ItemHitTransportTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, source: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun project(label: String): Path = temp.resolve(label).createDirectories().also {
        put(it, "gradle.properties", "mod_id=example\n")
    }

    @Test fun toolOnlyRequestIsLazyIdempotentAndOwnsOneSharedHelperAndMixin() {
        val root = project("tool-only")
        val mixins = Neo2612GeneratedMixins()
        val transport = Neo2612ItemHitTransport(root, mixins)

        assertTrue(transport.generated().isEmpty())
        assertTrue(transport.notes().isEmpty())
        assertTrue(mixins.registered(root).isEmpty())

        val first = transport.request()
        val second = transport.request()
        assertEquals("com.modporter.generated.example.v2612.items.LegacyItemHitFrames", first)
        assertEquals(first, second)

        val generated = transport.generated()
        assertEquals(1, generated.size)
        val (path, frames) = generated.entries.single()
        assertTrue(path.endsWith("src/main/java/com/modporter/generated/example/v2612/items/LegacyItemHitFrames.java"))
        assertTrue(frames.startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertContains(frames, "frame.stack == stack")
        assertContains(frames, "frame.initialItem == item")
        assertContains(frames, "Item hit frames closed out of order")

        val mixin = mixins.registered(root).single()
        assertEquals("LegacyItemHitMixin", mixin.name)
        assertEquals("net.minecraft.world.item.ItemStack", mixin.target)
        assertEquals("net/minecraft/world/item/ItemStack.java", mixin.targetSource)
        assertEquals("15d4b428b48d6a84f0b14683a23f23c5c0adc2dee4638cd1d857c05e7a38c98c", mixin.targetSourceSha256)
        assertContains(mixin.source, "@WrapMethod")
        assertContains(mixin.source, "wrapoperation.Operation")
        assertContains(mixin.source, "open(stack, stack.getItem())")
        assertContains(mixin.source, "active((ItemStack) (Object) this)")
        assertContains(mixin.source, "require = 1")

        val note = transport.notes().single()
        assertContains(note.text, "ITEM_USED")
        assertContains(note.text, "skips Player postHurtEnemy")
    }

    @Test fun activationValidatesBeforeRequestAndReturnsFreshFirstBodyStatements() {
        val root = project("activation")
        val mixins = Neo2612GeneratedMixins()
        val transport = Neo2612ItemHitTransport(root, mixins)

        val failure = assertFailsWith<IllegalArgumentException> { transport.activation("not an identifier") }
        assertContains(failure.message.orEmpty(), "not a Java identifier")
        assertTrue(transport.generated().isEmpty())
        assertTrue(mixins.registered(root).isEmpty())

        val first = transport.activation("stack")
        val second = transport.activation("stack")
        assertTrue(first !== second)
        assertEquals(
            "com.modporter.generated.example.v2612.items.LegacyItemHitFrames.activate(stack, this);",
            first.toString()
        )
        assertEquals(1, mixins.registered(root).size)
        assertEquals(1, transport.generated().size)
    }

    @Test fun generatedSharedSourcesCompileAgainstPinnedShapes() {
        val root = project("generated")
        val mixins = Neo2612GeneratedMixins()
        val transport = Neo2612ItemHitTransport(root, mixins)
        transport.request()
        val mixin = mixins.registered(root).single().source
            .replace("@PACKAGE@", "com.modporter.generated.example.v2612.mixin")

        compileOnly("generated", targetApi() + mixinApi() + mapOf(
            "com/modporter/generated/example/v2612/items/LegacyItemHitFrames.java" to transport.generated().values.single(),
            "com/modporter/generated/example/v2612/mixin/LegacyItemHitMixin.java" to mixin
        ))
    }

    @Test fun independentToolRuntimeRestoresTrueAndStatButKeepsNativeBreakPostGuard() {
        val root = project("runtime")
        val transport = Neo2612ItemHitTransport(root, Neo2612GeneratedMixins())
        transport.request()

        val oldResult = compileAndInvoke("old-runtime", runtimeSources(target = false), "run")
        val targetSources = runtimeSources(target = true) + mapOf(
            "com/modporter/generated/example/v2612/items/LegacyItemHitFrames.java" to transport.generated().values.single(),
            "com/modporter/generated/example/v2612/items/ItemHitFrameProbe.java" to frameProbe()
        )
        val targetResult = compileAndInvoke("target-runtime", targetSources, "run")

        assertEquals(oldResult, targetResult)
        assertContains(targetResult, "normal=true,1,1,1,1")
        assertContains(targetResult, "break=true,0,1,1,0")
        assertContains(targetResult, "infinite=true,1,0,1,1")
        assertContains(targetResult, "empty=false,0,0,0,0")
        assertEquals("true,1,0", compileAndInvoke("target-non-player", targetSources, "nonPlayer"))
        assertEquals("false,false,true,false,true,true,true,0", compileAndInvoke("target-frames", targetSources, "frames"))
        assertEquals("0,0", compileAndInvoke("target-exception", targetSources, "exceptionCleanup"))
        assertEquals("1,0", compileAndInvoke("target-direct", targetSources, "directCallback"))
    }

    private fun runtimeSources(target: Boolean): Map<String, String> {
        val itemHit = if (target) "public void hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {}"
            else "public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) { return false; }"
        val toolHit = if (target) """
            @Override public void hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
                com.modporter.generated.example.v2612.items.LegacyItemHitFrames.activate(stack, this);
                stack.hurtAndBreak(1, attacker, EquipmentSlot.MAINHAND);
            }
        """ else """
            @Override public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
                stack.hurtAndBreak(1, attacker, EquipmentSlot.MAINHAND);
                return true;
            }
        """
        val stack = if (target) targetItemStack() else oldItemStack()
        val driverExtras = if (target) """
            public static String frames() { return com.modporter.generated.example.v2612.items.ItemHitFrameProbe.exercise(); }
            public static String exceptionCleanup() {
                ItemStack stack = new ItemStack(new ExplodingTool(new Item.Properties()), 1, 4, 0);
                try { stack.hurtEnemy(new LivingEntity(false), new Player(false)); }
                catch (IllegalStateException expected) {
                    return com.modporter.generated.example.v2612.items.ItemHitFrameProbe.depth() + "," + stack.mutations;
                }
                throw new AssertionError("expected callback failure");
            }
            public static String directCallback() {
                ToolItem item = new ToolItem(new Item.Properties());
                ItemStack stack = new ItemStack(item, 1, 4, 0);
                item.hurtEnemy(stack, new LivingEntity(false), new LivingEntity(false));
                return stack.mutations + "," + com.modporter.generated.example.v2612.items.ItemHitFrameProbe.depth();
            }
        """ else """
            public static String frames() { return "target-only"; }
            public static String exceptionCleanup() { return "target-only"; }
            public static String directCallback() { return "target-only"; }
        """
        val exploding = if (target) mapOf("example/ExplodingTool.java" to """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.*;
            public final class ExplodingTool extends DiggerItem {
                public ExplodingTool(Properties properties) { super(properties); }
                @Override public void hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
                    com.modporter.generated.example.v2612.items.LegacyItemHitFrames.activate(stack, this);
                    throw new IllegalStateException("boom");
                }
            }
        """) else emptyMap()

        return mapOf(
            "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND }",
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity {
                    private final boolean infinite;
                    public LivingEntity(boolean infinite) { this.infinite = infinite; }
                    public boolean hasInfiniteMaterials() { return infinite; }
                }
            """,
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                public final class Player extends net.minecraft.world.entity.LivingEntity {
                    public int stats;
                    public Player(boolean infinite) { super(infinite); }
                    public void awardStat() { stats++; }
                }
            """,
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                import net.minecraft.world.entity.LivingEntity;
                public class Item {
                    public Item(Properties properties) {}
                    $itemHit
                    public void postHurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {}
                    public static class Properties {}
                }
            """,
            "net/minecraft/world/item/DiggerItem.java" to """
                package net.minecraft.world.item;
                public class DiggerItem extends Item { public DiggerItem(Properties properties) { super(properties); } }
            """,
            "net/minecraft/world/item/Items.java" to """
                package net.minecraft.world.item;
                public final class Items { public static final Item AIR = new Item(new Item.Properties()); }
            """,
            "net/minecraft/world/item/ItemStack.java" to stack,
            "example/ToolItem.java" to """
                package example;
                import net.minecraft.world.item.*;
                import net.minecraft.world.entity.*;
                public final class ToolItem extends DiggerItem {
                    public ToolItem(Properties properties) { super(properties); }
                    $toolHit
                }
            """,
            "probe/Driver.java" to """
                package probe;
                import example.*;
                import net.minecraft.world.entity.*;
                import net.minecraft.world.entity.player.Player;
                import net.minecraft.world.item.*;
                public final class Driver {
                    private static String scenario(String name, int count, int max, boolean infinite) {
                        ToolItem item = new ToolItem(new Item.Properties());
                        ItemStack stack = new ItemStack(item, count, max, 0);
                        Player attacker = new Player(infinite);
                        boolean hit = stack.hurtEnemy(new LivingEntity(false), attacker);
                        if (hit && !stack.isEmpty()) stack.postHurtEnemy(new LivingEntity(false), attacker);
                        return name + "=" + hit + "," + stack.count + "," + stack.mutations + "," + attacker.stats + "," + stack.postCalls;
                    }
                    public static String run() {
                        return String.join(";",
                            scenario("normal", 1, 4, false),
                            scenario("break", 1, 1, false),
                            scenario("infinite", 1, 4, true),
                            scenario("empty", 0, 4, false));
                    }
                    public static String nonPlayer() {
                        ToolItem item = new ToolItem(new Item.Properties());
                        ItemStack stack = new ItemStack(item, 1, 4, 0);
                        boolean hit = stack.hurtEnemy(new LivingEntity(false), new LivingEntity(false));
                        return hit + "," + stack.count + ",0";
                    }
                    $driverExtras
                }
            """
        ) + exploding
    }

    private fun oldItemStack(): String = """
        package net.minecraft.world.item;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.entity.player.Player;
        public class ItemStack {
            private final Item item;
            public int count, damage, maxDamage, mutations, postCalls;
            public ItemStack(Item item, int count, int maxDamage, int damage) {
                this.item = item; this.count = count; this.maxDamage = maxDamage; this.damage = damage;
            }
            public Item getItem() { return count <= 0 ? Items.AIR : item; }
            public boolean isEmpty() { return count <= 0; }
            public void hurtAndBreak(int amount, LivingEntity owner, EquipmentSlot slot) {
                if (isEmpty() || owner.hasInfiniteMaterials()) return;
                damage += amount; mutations++;
                if (damage >= maxDamage) count = 0;
            }
            public boolean hurtEnemy(LivingEntity mob, LivingEntity attacker) {
                Item usedItem = getItem();
                boolean result = usedItem.hurtEnemy(this, mob, attacker);
                if (result && attacker instanceof Player player) player.awardStat();
                return result;
            }
            public void postHurtEnemy(LivingEntity mob, LivingEntity attacker) {
                postCalls++; getItem().postHurtEnemy(this, mob, attacker);
            }
        }
    """

    private fun targetItemStack(): String = """
        package net.minecraft.world.item;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.entity.player.Player;
        import com.modporter.generated.example.v2612.items.LegacyItemHitFrames;
        public class ItemStack {
            private final Item item;
            public int count, damage, maxDamage, mutations, postCalls;
            public ItemStack(Item item, int count, int maxDamage, int damage) {
                this.item = item; this.count = count; this.maxDamage = maxDamage; this.damage = damage;
            }
            public Item getItem() { return count <= 0 ? Items.AIR : item; }
            public boolean isEmpty() { return count <= 0; }
            public void hurtAndBreak(int amount, LivingEntity owner, EquipmentSlot slot) {
                if (isEmpty() || owner.hasInfiniteMaterials()) return;
                damage += amount; mutations++;
                if (damage >= maxDamage) count = 0;
            }
            public boolean hurtEnemy(LivingEntity mob, LivingEntity attacker) {
                LegacyItemHitFrames.Frame frame = LegacyItemHitFrames.open(this, getItem());
                try {
                    Item usedItem = getItem();
                    usedItem.hurtEnemy(this, mob, attacker);
                    boolean result = LegacyItemHitFrames.active(this);
                    if (result && attacker instanceof Player player) player.awardStat();
                    return result;
                } finally {
                    LegacyItemHitFrames.close(frame);
                }
            }
            public void postHurtEnemy(LivingEntity mob, LivingEntity attacker) {
                postCalls++; getItem().postHurtEnemy(this, mob, attacker);
            }
        }
    """

    private fun frameProbe(): String = """
        package com.modporter.generated.example.v2612.items;
        import net.minecraft.world.item.*;
        public final class ItemHitFrameProbe {
            public static int depth() { return LegacyItemHitFrames.frameDepth(); }
            public static String exercise() {
                Item first = new Item(new Item.Properties());
                Item second = new Item(new Item.Properties());
                ItemStack firstStack = new ItemStack(first, 1, 4, 0);
                ItemStack secondStack = new ItemStack(second, 1, 4, 0);
                LegacyItemHitFrames.Frame outer = LegacyItemHitFrames.open(firstStack, first);
                LegacyItemHitFrames.activate(secondStack, first);
                boolean mismatchedStack = LegacyItemHitFrames.active(firstStack);
                LegacyItemHitFrames.activate(firstStack, second);
                boolean mismatchedItem = LegacyItemHitFrames.active(firstStack);
                LegacyItemHitFrames.activate(firstStack, first);
                boolean outerActive = LegacyItemHitFrames.active(firstStack);
                LegacyItemHitFrames.Frame inner = LegacyItemHitFrames.open(secondStack, second);
                boolean outerHidden = LegacyItemHitFrames.active(firstStack);
                LegacyItemHitFrames.activate(secondStack, second);
                boolean innerActive = LegacyItemHitFrames.active(secondStack);
                boolean refused = false;
                try { LegacyItemHitFrames.close(outer); }
                catch (IllegalStateException expected) { refused = true; }
                boolean innerStillActive = LegacyItemHitFrames.active(secondStack);
                LegacyItemHitFrames.close(inner);
                boolean outerRestored = LegacyItemHitFrames.active(firstStack);
                LegacyItemHitFrames.close(outer);
                return mismatchedStack + "," + mismatchedItem + "," + outerActive + "," + outerHidden + "," +
                    innerActive + "," + refused + "," + innerStillActive + "," + depth();
            }
        }
    """

    private fun targetApi(): Map<String, String> = mapOf(
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/world/item/ItemStack.java" to """
            package net.minecraft.world.item;
            public class ItemStack { public Item getItem() { return new Item(); } }
        """
    )

    private fun mixinApi(): Map<String, String> = mapOf(
        "com/llamalad7/mixinextras/injector/ModifyExpressionValue.java" to """
            package com.llamalad7.mixinextras.injector;
            import java.lang.annotation.*;
            import org.spongepowered.asm.mixin.injection.At;
            @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD)
            public @interface ModifyExpressionValue { String[] method(); At at(); int require() default -1; }
        """,
        "com/llamalad7/mixinextras/injector/wrapmethod/WrapMethod.java" to """
            package com.llamalad7.mixinextras.injector.wrapmethod;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD)
            public @interface WrapMethod { String[] method(); }
        """,
        "com/llamalad7/mixinextras/injector/wrapoperation/Operation.java" to """
            package com.llamalad7.mixinextras.injector.wrapoperation;
            @FunctionalInterface public interface Operation<T> { T call(Object... arguments); }
        """,
        "org/spongepowered/asm/mixin/Mixin.java" to """
            package org.spongepowered.asm.mixin;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.TYPE)
            public @interface Mixin { Class<?>[] value(); }
        """,
        "org/spongepowered/asm/mixin/injection/At.java" to """
            package org.spongepowered.asm.mixin.injection;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME) @Target({})
            public @interface At { String value(); String target() default ""; }
        """
    )

    private fun compileOnly(label: String, sources: Map<String, String>) {
        compile(label, sources)
    }

    private fun compileAndInvoke(label: String, sources: Map<String, String>, method: String): String {
        val output = compile(label, sources)
        return URLClassLoader(arrayOf(output.toUri().toURL()), null).use { loader ->
            loader.loadClass("probe.Driver").getMethod(method).invoke(null) as String
        }
    }

    private fun compile(label: String, sources: Map<String, String>): Path {
        val root = temp.resolve("compile-$label").createDirectories()
        val files = sources.map { (path, source) -> put(root, path, source).toString() }
        val output = root.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        val result = requireNotNull(ToolProvider.getSystemJavaCompiler()).run(
            null, diagnostics, diagnostics, *(listOf("-proc:none", "-d", output.toString()) + files).toTypedArray()
        )
        assertEquals(0, result, diagnostics.toString())
        return output
    }
}
