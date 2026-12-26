package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ItemHitTransport
import com.modporter.rules.neoforge1211to2612.Neo2612PlainItemHits
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class Neo2612PlainItemHitsTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val original: Map<String, String>
    )
    private data class Applied(
        val planner: Neo2612PlainItemHits,
        val mixins: Neo2612GeneratedMixins,
        val printed: Map<String, String>
    )

    private fun put(root: Path, relative: String, source: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun fixture(label: String, sources: Map<String, String> = sourceProject()): Fixture {
        val root = temp.resolve(label).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val apiRoot = root.resolve("api")
        val sourceRoot = root.resolve("src/main/java")
        oldApi().forEach { (path, source) -> put(apiRoot, path, source) }
        val files = sources.map { (path, source) -> put(sourceRoot, path, source) }
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = files.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
        return Fixture(root, units, solver, sources.mapValues { it.value.trimIndent() })
    }

    private fun apply(fixture: Fixture): Applied {
        val mixins = Neo2612GeneratedMixins()
        val before = fixture.units.associateWith { LexicalPreservingPrinter.print(it) }
        val planner = Neo2612PlainItemHits(fixture.root, fixture.units, fixture.solver, mixins)
        assertEquals(before, fixture.units.associateWith { LexicalPreservingPrinter.print(it) }, "planning must not mutate source")
        fixture.units.forEach { unit -> planner.plan(unit).forEach { it() } }
        fixture.units.forEach { unit -> planner.lateActions(unit).forEach { it() } }

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val sourceRoot = fixture.root.resolve("src/main/java")
        val printed = fixture.units.associate { unit ->
            val relative = sourceRoot.relativize(unit.storage.orElseThrow().path).toString().replace('\\', '/')
            val source = LexicalPreservingPrinter.print(unit)
            assertEquals(parser.parse(unit.toString()).result.orElseThrow(), parser.parse(source).result.orElseThrow(), source)
            relative to source
        }
        return Applied(planner, mixins, printed)
    }

    @Test fun retainsAuthoredNodesCommentsCallersAndLegalReparsedOutput() {
        val fixture = fixture("identity")
        val perkin = fixture.units.single { it.primaryTypeName.orElse("") == "PerkinSpear" }
        val method = perkin.findAll(MethodDeclaration::class.java).single { it.nameAsString == "hurtEnemy" }
        val body = method.body.orElseThrow()
        val wear = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "hurtAndBreak" }
        val calls = fixture.units.single { it.primaryTypeName.orElse("") == "Calls" }
        val direct = calls.findAll(MethodCallExpr::class.java).single { it.nameAsString == "hurtEnemy" }
        val scope = direct.scope.orElseThrow()
        val arguments = direct.arguments.toList()
        val reference = calls.findAll(MethodReferenceExpr::class.java).single { it.identifier == "hurtEnemy" }

        val applied = apply(fixture)

        assertSame(body, method.body.orElseThrow())
        assertTrue(body.findAll(MethodCallExpr::class.java).any { it === wear })
        assertSame(scope, direct.scope.orElseThrow())
        arguments.forEachIndexed { index, argument -> assertSame(argument, direct.getArgument(index)) }
        assertEquals("modporter\$legacyHurtEnemy", method.nameAsString)
        assertEquals("modporter\$legacyHurtEnemy", direct.nameAsString)
        assertEquals("modporter\$legacyHurtEnemy", reference.identifier)
        val wrapper = perkin.findAll(MethodDeclaration::class.java).single { it.nameAsString == "hurtEnemy" }
        assertTrue(wrapper.type.isVoidType)
        assertContains(wrapper.body.orElseThrow().toString(), "LegacyItemHitFrames.activate(stack, this);")
        assertContains(wrapper.body.orElseThrow().toString(), "this.modporter\$legacyHurtEnemy")
        val printed = applied.printed.getValue("example/PerkinSpear.java")
        assertContains(printed, "// exact authored wear call")
        assertContains(printed, "boolean modporter\$legacyHurtEnemy")
        assertEquals(setOf("modporter\$legacyHurtEnemy"), applied.planner.names())
        assertTrue(applied.planner.generated().values.single().startsWith("// SPDX-License-Identifier: Apache-2.0"))
        val mixin = applied.mixins.registered(fixture.root).single()
        assertEquals("LegacyItemHitMixin", mixin.name)
        assertEquals("net.minecraft.world.item.ItemStack", mixin.target)
        assertContains(mixin.source, "@WrapMethod")
        assertContains(mixin.source, "wrapoperation.Operation")
        assertContains(mixin.source, "open(stack, stack.getItem())")
        assertContains(mixin.source, "active((ItemStack) (Object) this)")
        assertContains(mixin.source, "@ModifyExpressionValue")
        assertContains(mixin.source, "require = 1")
        val frames = applied.planner.generated().values.single()
        assertContains(frames, "Frame(ItemStack stack, Item initialItem)")
        assertContains(frames, "frame.stack == stack")
        assertContains(frames, "frame.initialItem == item")

        val second = Neo2612PlainItemHits(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
        assertTrue(fixture.units.all { second.plan(it).isEmpty() })
        assertTrue(second.generated().isEmpty())
    }

    @Test fun acceptsAnExplicitSharedTransportOwner() {
        val fixture = fixture("shared-owner")
        val mixins = Neo2612GeneratedMixins()
        val shared = Neo2612ItemHitTransport(fixture.root, mixins)
        val planner = Neo2612PlainItemHits(fixture.root, fixture.units, fixture.solver, mixins, shared)

        assertEquals(shared.generated(), planner.generated())
        assertEquals(1, mixins.registered(fixture.root).size)
        fixture.units.forEach { unit -> planner.plan(unit).forEach { it() } }
        val wrapper = fixture.units.single { it.primaryTypeName.orElse("") == "PerkinSpear" }
            .findAll(MethodDeclaration::class.java).single { it.nameAsString == "hurtEnemy" }
        assertContains(wrapper.body.orElseThrow().toString(), "LegacyItemHitFrames.activate(stack, this);")
    }

    @Test fun selectsCollisionSafeLegacyName() {
        val collided = perkinSource("true").replace(
            "private boolean allow(LivingEntity target) { return target != null; }",
            "private boolean modporter\$legacyHurtEnemy() { return false; }\n    " +
                "private boolean allow(LivingEntity target) { return target != null; }"
        )
        val fixture = fixture("collision", sourceProject(itemSource = collided))
        val applied = apply(fixture)
        val perkin = fixture.units.single { it.primaryTypeName.orElse("") == "PerkinSpear" }
        val retained = perkin.findAll(MethodDeclaration::class.java).single { it.parameters.size == 3 && it.type.isPrimitiveType }
        val calls = fixture.units.single { it.primaryTypeName.orElse("") == "Calls" }
        val direct = calls.findAll(MethodCallExpr::class.java).single { it.arguments.size == 3 }
        val reference = calls.findAll(MethodReferenceExpr::class.java).single()

        assertEquals("modporter\$legacyHurtEnemy2", retained.nameAsString)
        assertEquals("modporter\$legacyHurtEnemy2", direct.nameAsString)
        assertEquals("modporter\$legacyHurtEnemy2", reference.identifier)
        assertEquals(setOf("modporter\$legacyHurtEnemy2"), applied.planner.names())
        assertContains(applied.printed.getValue("example/PerkinSpear.java"), "this.modporter\$legacyHurtEnemy2")
    }

    @Test fun generatedMixinAndFramesCompileAgainstPinnedMethodShapes() {
        val fixture = fixture("generated-mixin-source")
        val applied = apply(fixture)
        val mixin = applied.mixins.registered(fixture.root).single().source
            .replace("@PACKAGE@", "com.modporter.generated.example.v2612.items")
        compileOnly("generated-mixin", targetApi() + mixinApi() + mapOf(
            "com/modporter/generated/example/v2612/items/LegacyItemHitFrames.java" to applied.planner.generated().values.single(),
            "com/modporter/generated/example/v2612/items/LegacyItemHitMixin.java" to mixin
        ))
    }

    @Test fun sourceModelKeepsHitStatAndNativeBreakPostGuardWithDirectEvaluationOrder() {
        val fixture = fixture("execution")
        val applied = apply(fixture)
        val oldResult = compileAndRun("old-runtime", fixture.original + oldApi() + ("probe/Driver.java" to driver(false)))
        val targetSources = applied.printed + targetApi() + mapOf(
            "com/modporter/generated/example/v2612/items/LegacyItemHitFrames.java" to applied.planner.generated().values.single(),
            "com/modporter/generated/example/v2612/items/PlainItemHitFrameProbe.java" to frameProbe(),
            "probe/Driver.java" to driver(true)
        )
        val targetResult = compileAndRun("target-runtime", targetSources)
        assertEquals(oldResult, targetResult)
        assertContains(targetResult, "normal=true,1,1,1,1")
        assertContains(targetResult, "break=true,0,1,1,0")
        assertContains(targetResult, "infinite=true,1,0,1,1")
        assertContains(targetResult, "empty=false,0,0,0,0")
        assertContains(targetResult, "direct=true,RSTAB,1")
        assertEquals("true,1,0,1", compileAndInvoke("target-non-player", targetSources, "targetNonPlayer"))
        assertEquals("false,false,true,false,true,true,true,0", compileAndInvoke("target-frames", targetSources, "targetFrameSafety"))
        assertEquals("0,0", compileAndInvoke("target-exception", targetSources, "targetExceptionCleanup"))
        assertEquals("1,0", compileAndInvoke("target-direct-wrapper", targetSources, "targetDirectWrapper"))
    }

    @Test fun refusesVetoComputedDescendantsAndConsumedItemDispatch() {
        fun refusal(label: String, sources: Map<String, String>, fragment: String) {
            val failure = assertFailsWith<IllegalArgumentException> {
                val fixture = fixture(label, sources)
                Neo2612PlainItemHits(fixture.root, fixture.units, fixture.solver, Neo2612GeneratedMixins())
            }
            assertContains(failure.message.orEmpty(), fragment)
        }

        refusal("false", sourceProject(itemSource = perkinSource("false")), "constant true")
        refusal("computed", sourceProject(itemSource = perkinSource("allow(target)")), "constant true")
        refusal("descendant", sourceProject() + ("example/Child.java" to """
            package example;
            public final class Child extends PerkinSpear {
                public Child(net.minecraft.world.item.Item.Properties properties) { super(properties); }
            }
        """), "project descendant")
        refusal("item-alias", sourceProject(extra = """
            static boolean alias(Item item, ItemStack stack, LivingEntity target, LivingEntity attacker) {
                return item.hurtEnemy(stack, target, attacker);
            }
        """), "Consumed Item-typed")
        refusal("item-reference", sourceProject(extra = """
            static Hit alias(Item item) { return item::hurtEnemy; }
        """), "Item-typed hurtEnemy method reference")
        refusal("unresolved", sourceProject(extra = """
            static boolean unknown(MissingItem item, ItemStack stack, LivingEntity target, LivingEntity attacker) {
                return item.hurtEnemy(stack, target, attacker);
            }
        """), "Cannot source-bind")
        refusal("unresolved-descendant", sourceProject() + ("example/Unknown.java" to """
            package example;
            public final class Unknown extends MissingBase {}
        """), "Cannot classify possible project descendant")
    }

    @Test fun ignoredItemDispatchRemainsLegalWhileToolCallbacksStayWithTheirFamily() {
        val ignored = fixture("ignored", sourceProject(extra = """
            static void ignored(Item item, ItemStack stack, LivingEntity target, LivingEntity attacker) {
                item.hurtEnemy(stack, target, attacker);
            }
        """))
        val applied = apply(ignored)
        assertContains(applied.printed.getValue("example/Calls.java"), "item.hurtEnemy(stack, target, attacker);")

        val tool = fixture("tool", mapOf("example/Tool.java" to """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.LivingEntity;
            public final class Tool extends DiggerItem {
                public Tool(Properties properties) { super(properties); }
                @Override public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) { return true; }
            }
        """))
        val planner = Neo2612PlainItemHits(tool.root, tool.units, tool.solver, Neo2612GeneratedMixins())
        assertTrue(tool.units.all { planner.plan(it).isEmpty() })
        assertTrue(planner.generated().isEmpty())

        val blockItem = fixture("block-item", mapOf("example/Skillet.java" to """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.LivingEntity;
            public final class Skillet extends BlockItem {
                public Skillet(Properties properties) { super(properties); }
                @Override public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) { return true; }
            }
        """))
        val blockApplied = apply(blockItem)
        val skilletOut = blockApplied.printed.getValue("example/Skillet.java")
        assertContains(skilletOut, "modporter\$legacyHurtEnemy(")
        assertContains(skilletOut, "LegacyItemHitFrames.activate(stack, this);")
    }

    private fun sourceProject(itemSource: String = perkinSource("true"), extra: String = ""): Map<String, String> = mapOf(
        "example/Trace.java" to """
            package example;
            public final class Trace {
                private static final StringBuilder VALUE = new StringBuilder();
                public static void add(String value) { VALUE.append(value); }
                public static void clear() { VALUE.setLength(0); }
                public static String value() { return VALUE.toString(); }
            }
        """,
        "example/PerkinSpear.java" to itemSource,
        "example/Calls.java" to """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.entity.LivingEntity;
            public final class Calls {
                public interface Hit { boolean apply(ItemStack stack, LivingEntity target, LivingEntity attacker); }
                public static PerkinSpear spear;
                public static ItemStack stack;
                public static LivingEntity target;
                public static LivingEntity attacker;
                static PerkinSpear receiver() { Trace.add("R"); return spear; }
                static ItemStack stack() { Trace.add("S"); return stack; }
                static LivingEntity target() { Trace.add("T"); return target; }
                static LivingEntity attacker() { Trace.add("A"); return attacker; }
                public static boolean direct() { return receiver().hurtEnemy(stack(), target(), attacker()); }
                public static Hit reference(PerkinSpear value) { return value::hurtEnemy; }
                $extra
            }
        """
    )

    private fun perkinSource(result: String): String = """
        package example;
        import net.minecraft.world.entity.EquipmentSlot;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;
        public class PerkinSpear extends Item {
            public PerkinSpear(Properties properties) { super(properties); }
            private boolean allow(LivingEntity target) { return target != null; }
            @Override
            public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
                Trace.add("B");
                if (target == null) throw new IllegalStateException("boom");
                // exact authored wear call
                stack.hurtAndBreak(1, attacker, EquipmentSlot.MAINHAND);
                return $result;
            }
        }
    """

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

    private fun oldApi(): Map<String, String> = commonApi() + mapOf(
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            import net.minecraft.world.entity.LivingEntity;
            public class Item {
                public Item(Properties properties) {}
                public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) { return false; }
                public void postHurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {}
                public static class Properties { public Properties durability(int value) { return this; } }
            }
        """,
        "net/minecraft/world/item/DiggerItem.java" to """
            package net.minecraft.world.item;
            public class DiggerItem extends Item { public DiggerItem(Properties properties) { super(properties); } }
        """,
        "net/minecraft/world/item/BlockItem.java" to """
            package net.minecraft.world.item;
            public class BlockItem extends Item { public BlockItem(Properties properties) { super(properties); } }
        """,
        "net/minecraft/world/item/ItemStack.java" to oldItemStack()
    )

    private fun targetApi(): Map<String, String> = commonApi() + mapOf(
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            import net.minecraft.world.entity.LivingEntity;
            public class Item {
                public Item(Properties properties) {}
                public void hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {}
                public void postHurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {}
                public static class Properties { public Properties durability(int value) { return this; } }
            }
        """,
        "net/minecraft/world/item/DiggerItem.java" to """
            package net.minecraft.world.item;
            public class DiggerItem extends Item { public DiggerItem(Properties properties) { super(properties); } }
        """,
        "net/minecraft/world/item/BlockItem.java" to """
            package net.minecraft.world.item;
            public class BlockItem extends Item { public BlockItem(Properties properties) { super(properties); } }
        """,
        "net/minecraft/world/item/ItemStack.java" to targetItemStack()
    )

    private fun commonApi(): Map<String, String> = mapOf(
        "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND }",
        "net/minecraft/world/entity/LivingEntity.java" to """
            package net.minecraft.world.entity;
            public class LivingEntity {
                private final boolean infinite;
                public LivingEntity() { this(false); }
                public LivingEntity(boolean infinite) { this.infinite = infinite; }
                public boolean hasInfiniteMaterials() { return infinite; }
            }
        """,
        "net/minecraft/world/entity/player/Player.java" to """
            package net.minecraft.world.entity.player;
            public class Player extends net.minecraft.world.entity.LivingEntity {
                public int stats;
                public Player(boolean infinite) { super(infinite); }
                public void awardStat() { stats++; }
            }
        """,
        "net/minecraft/world/item/Items.java" to """
            package net.minecraft.world.item;
            public final class Items { public static final Item AIR = new Item(new Item.Properties()); }
        """
    )

    private fun oldItemStack(): String = """
        package net.minecraft.world.item;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.entity.player.Player;
        public class ItemStack {
            private final Item item;
            public int count, damage, maxDamage, mutations, breaks, postCalls;
            public ItemStack(Item item, int count, int maxDamage, int damage) {
                this.item = item; this.count = count; this.maxDamage = maxDamage; this.damage = damage;
            }
            public Item getItem() { return count <= 0 ? Items.AIR : item; }
            public boolean isEmpty() { return count <= 0; }
            public void hurtAndBreak(int amount, LivingEntity owner, EquipmentSlot slot) {
                if (count <= 0 || owner.hasInfiniteMaterials()) return;
                damage += amount; mutations++;
                if (damage >= maxDamage) { count = 0; breaks++; }
            }
            public boolean hurtEnemy(LivingEntity mob, Player attacker) {
                Item usedItem = getItem();
                if (usedItem.hurtEnemy(this, mob, attacker)) { attacker.awardStat(); return true; }
                return false;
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
            public int count, damage, maxDamage, mutations, breaks, postCalls;
            public ItemStack(Item item, int count, int maxDamage, int damage) {
                this.item = item; this.count = count; this.maxDamage = maxDamage; this.damage = damage;
            }
            public Item getItem() { return count <= 0 ? Items.AIR : item; }
            public boolean isEmpty() { return count <= 0; }
            public void hurtAndBreak(int amount, LivingEntity owner, EquipmentSlot slot) {
                if (count <= 0 || owner.hasInfiniteMaterials()) return;
                damage += amount; mutations++;
                if (damage >= maxDamage) { count = 0; breaks++; }
            }
            public boolean hurtEnemy(LivingEntity mob, LivingEntity attacker) {
                Item initialItem = getItem();
                LegacyItemHitFrames.Frame frame = LegacyItemHitFrames.open(this, initialItem);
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
        public final class PlainItemHitFrameProbe {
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
                boolean rejectedOutOfOrder = false;
                try {
                    LegacyItemHitFrames.close(outer);
                } catch (IllegalStateException expected) {
                    rejectedOutOfOrder = true;
                }
                LegacyItemHitFrames.close(inner);
                boolean outerRestored = LegacyItemHitFrames.active(firstStack);
                LegacyItemHitFrames.close(outer);
                return mismatchedStack + "," + mismatchedItem + "," + outerActive + "," + outerHidden + "," +
                    innerActive + "," + rejectedOutOfOrder + "," + outerRestored + "," + depth();
            }
        }
    """

    private fun driver(target: Boolean): String {
        val targetOnly = if (target) """
            public static String targetFrameSafety() {
                return com.modporter.generated.example.v2612.items.PlainItemHitFrameProbe.exercise();
            }
            public static String targetExceptionCleanup() {
                PerkinSpear item = new PerkinSpear(new Item.Properties());
                ItemStack stack = new ItemStack(item, 1, 4, 0);
                try {
                    stack.hurtEnemy(null, new Player(false));
                    return "missing-exception";
                } catch (IllegalStateException expected) {
                    return com.modporter.generated.example.v2612.items.PlainItemHitFrameProbe.depth() + "," + stack.mutations;
                }
            }
            public static String targetDirectWrapper() {
                PerkinSpear item = new PerkinSpear(new Item.Properties());
                ItemStack stack = new ItemStack(item, 1, 4, 0);
                item.hurtEnemy(stack, new LivingEntity(false), new LivingEntity(false));
                return stack.mutations + "," + com.modporter.generated.example.v2612.items.PlainItemHitFrameProbe.depth();
            }
        """ else ""
        val nonPlayer = if (target) """
            public static String targetNonPlayer() {
                PerkinSpear item = new PerkinSpear(new Item.Properties());
                ItemStack stack = new ItemStack(item, 1, 4, 0);
                LivingEntity attacker = new LivingEntity(false);
                boolean hit = stack.hurtEnemy(new LivingEntity(false), attacker);
                if (hit && !stack.isEmpty()) stack.postHurtEnemy(new LivingEntity(false), attacker);
                return hit + "," + stack.count + ",0," + stack.postCalls;
            }
        """ else "public static String targetNonPlayer() { return \"old-only\"; }"
        return """
            package probe;
            import example.*;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.*;
            public final class Driver {
                private static String scenario(String name, int count, int max, int damage, boolean infinite) {
                    PerkinSpear item = new PerkinSpear(new Item.Properties());
                    ItemStack stack = new ItemStack(item, count, max, damage);
                    Player attacker = new Player(infinite);
                    LivingEntity mob = new LivingEntity(false);
                    boolean hit = stack.hurtEnemy(mob, attacker);
                    if (hit && !stack.isEmpty()) stack.postHurtEnemy(mob, attacker);
                    return name + "=" + hit + "," + stack.count + "," + stack.mutations + "," + attacker.stats + "," + stack.postCalls;
                }
                private static String direct() {
                    Calls.spear = new PerkinSpear(new Item.Properties());
                    Calls.stack = new ItemStack(Calls.spear, 1, 4, 0);
                    Calls.target = new LivingEntity(false);
                    Calls.attacker = new LivingEntity(false);
                    Trace.clear();
                    boolean result = Calls.direct();
                    return "direct=" + result + "," + Trace.value() + "," + Calls.stack.mutations;
                }
                public static String run() {
                    return String.join(";",
                        scenario("normal", 1, 4, 0, false),
                        scenario("break", 1, 1, 0, false),
                        scenario("infinite", 1, 4, 0, true),
                        scenario("empty", 0, 4, 0, false),
                        direct());
                }
                $nonPlayer
                $targetOnly
            }
        """
    }

    private fun compileAndRun(label: String, sources: Map<String, String>): String = compileAndInvoke(label, sources, "run")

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
        val root = temp.resolve(label).createDirectories()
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