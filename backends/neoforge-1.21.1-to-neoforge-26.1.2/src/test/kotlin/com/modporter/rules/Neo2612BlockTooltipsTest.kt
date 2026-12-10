package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 BlockItem#appendHoverText forwarded to Block#appendHoverText; 26.1.2 removed both, a generated Item mixin keeps it. */
class Neo2612BlockTooltipsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    private fun api(api: Path) = mapOf(
        "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
        "net/neoforged/api/distmarker/OnlyIn.java" to "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/world/item/TooltipFlag.java" to "package net.minecraft.world.item; public interface TooltipFlag {}",
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public class Component { public static Component literal(String text) { return null; } }",
        "net/minecraft/network/chat/MutableComponent.java" to "package net.minecraft.network.chat; public class MutableComponent extends Component {}",
        "net/createmod/catnip/lang/LangBuilder.java" to """
            package net.createmod.catnip.lang;
            public class LangBuilder {
                public void addTo(java.util.List<? super net.minecraft.network.chat.MutableComponent> tooltip) {}
            }
        """.trimIndent(),
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item { public static class TooltipContext {} public static class Properties {}
                public Item(Properties properties) {}
                public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {}
            }
        """.trimIndent(),
        "net/minecraft/world/item/AirItem.java" to """
            package net.minecraft.world.item;
            public class AirItem extends Item { public AirItem(net.minecraft.world.level.block.Block block, Properties properties) { super(properties); } }
        """.trimIndent(),
        "net/minecraft/world/level/block/Block.java" to """
            package net.minecraft.world.level.block;
            import net.minecraft.world.item.*;
            public class Block { public void appendHoverText(ItemStack stack, Item.TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {} }
        """.trimIndent(),
        "net/minecraft/world/level/block/ShulkerBoxBlock.java" to """
            package net.minecraft.world.level.block;
            import net.minecraft.world.item.*;
            public class ShulkerBoxBlock extends Block { @Override public void appendHoverText(ItemStack stack, Item.TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {} }
        """.trimIndent(),
    ).forEach { (name, value) -> put(api, name, value) }

    private fun run(api: Path, source: Path, mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(source)
    }

    @Test fun `block tooltips move to a generated interface called by the Item tooltip mixin`() {
        val api = temp.resolve("api"); api(api)
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val base = put(source, "src/main/java/example/BaseBlock.java", """
            package example;
            import java.util.List;
            import net.createmod.catnip.lang.LangBuilder;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            public class BaseBlock extends Block {
                @Override
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
                    super.appendHoverText(stack, context, tooltip, flag);
                    tooltip.add(Component.literal("base"));
                    tooltip.add(Component.literal("phase_" + (flag != null && stack != null ? 3 : stack == null ? "unknown_fools" : "unknown")));
                    tooltip.addAll(List.of(Component.literal("more")));
                    new LangBuilder().addTo(tooltip);
                    append(tooltip, Component.literal("shared"));
                }
                public static void append(List<Component> lines, Component component) { lines.add(component); }
            }
        """.trimIndent())
        val child = put(source, "src/main/java/example/ChildBlock.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            public class ChildBlock extends BaseBlock {
                @Override
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> lines, TooltipFlag flag) {
                    lines.add(Component.literal("child"));
                    super.appendHoverText(stack, context, lines, flag);
                }
            }
        """.trimIndent())
        val client = put(source, "src/main/java/example/ClientBlock.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.api.distmarker.*;
            public class ClientBlock extends Block {
                @Override
                @OnlyIn(Dist.CLIENT)
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
                    super.appendHoverText(stack, context, tooltip, flag);
                    tooltip.add(Component.literal("client"));
                }
            }
        """.trimIndent())
        val mixins = Neo2612GeneratedMixins()
        val result = run(api, source, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val contract = "com.modporter.generated.example.v2612.block.LegacyBlockTooltip"
        val baseText = base.readText()
        assertTrue(baseText.contains("implements $contract"), baseText)
        assertTrue(baseText.contains("public void modporterAppendHoverText(ItemStack stack, Item.TooltipContext context, net.minecraft.world.item.component.TooltipDisplay modporterTooltipDisplay, java.util.function.Consumer<net.minecraft.network.chat.Component> tooltip, TooltipFlag flag)"), baseText)
        assertFalse(baseText.contains("@Override"), baseText)
        assertFalse(baseText.contains("super.appendHoverText"), baseText)
        assertTrue(baseText.contains("tooltip.accept(Component.literal(\"base\"));"), baseText)
        // An argument JavaParser cannot type (a conditional of int and String in a concatenation) still appends to the output.
        assertTrue(baseText.contains("tooltip.accept(Component.literal(\"phase_\" + (flag != null && stack != null ? 3 : stack == null ? \"unknown_fools\" : \"unknown\")));"), baseText)
        assertTrue(baseText.contains("List.of(Component.literal(\"more\")).forEach(tooltip);"), baseText)
        assertContains(baseText, "import net.createmod.catnip.api.lang.LangBuilder;")
        val catnipAppend = StaticJavaParser.parse(baseText).findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)
            .single { it.nameAsString == "addTo" }
        assertEquals("LangBuilder", catnipAppend.scope.orElseThrow().asObjectCreationExpr().type.nameAsString)
        assertEquals("tooltip", catnipAppend.getArgument(0).toString())
        assertContains(baseText, "append(com.modporter.generated.example.v2612.tooltip.LegacyTooltipAppenders.asList(tooltip), Component.literal(\"shared\"));")
        assertContains(baseText, "public static void append(List<Component> lines, Component component)")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/tooltip/LegacyTooltipAppenders.java").isRegularFile())
        val childText = child.readText()
        assertFalse(childText.contains("implements"), childText)
        assertTrue(childText.contains("lines.accept(Component.literal(\"child\"));"), childText)
        assertTrue(childText.contains("super.modporterAppendHoverText(stack, context, modporterTooltipDisplay, lines, flag);"), childText)
        // The stripped 1.21.1 server override fell back to the empty Block method: off the client it returns.
        val clientText = client.readText()
        val method = StaticJavaParser.parse(clientText).getClassByName("ClientBlock").orElseThrow().getMethodsByName("modporterAppendHoverText").single()
        val guard = method.body.orElseThrow().getStatement(0).asIfStmt()
        assertEquals("return;", guard.thenStmt.asBlockStmt().statements.single().toString())
        assertFalse(clientText.contains("super."), clientText)
        assertFalse(clientText.contains("@OnlyIn"), clientText)
        assertTrue(clientText.contains("tooltip.accept(Component.literal(\"client\"));"), clientText)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyBlockTooltip.java").readText()
        assertTrue(generated.contains("default void modporterAppendHoverText("), generated)
        val mixin = mixins.registered(source).single { it.name == "LegacyBlockTooltipMixin" }
        assertEquals("net.minecraft.world.item.Item", mixin.target)
        assertTrue(mixin.source.contains("item.getBlock() instanceof $contract block"), mixin.source)
        assertTrue(mixin.source.contains("!((Object) this instanceof BannerItem)"), mixin.source)
        assertTrue(mixin.source.contains("at = @At(\"TAIL\")"), mixin.source)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBlockTooltipMixin.java").isRegularFile())
    }

    @Test fun `tooltips under a vanilla tooltip block, of an air item or read back fail closed`() {
        val api = temp.resolve("api"); api(api)
        val source = temp.resolve("refused").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val box = put(source, "src/main/java/example/BoxBlock.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.ShulkerBoxBlock;
            public class BoxBlock extends ShulkerBoxBlock {
                @Override
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
                    tooltip.add(Component.literal("box"));
                }
            }
        """.trimIndent())
        val reader = put(source, "src/main/java/example/ReaderBlock.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            public class ReaderBlock extends Block {
                @Override
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
                    appendWhenEmpty(tooltip);
                }
                static void appendWhenEmpty(List<Component> lines) {
                    if (lines.isEmpty()) lines.add(Component.literal("first"));
                }
            }
        """.trimIndent())
        val before = box.readText()
        val refused = run(api, source)
        assertTrue(refused.errors.any { "extends net.minecraft.world.level.block.ShulkerBoxBlock" in it && "item component tooltips" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "ReaderBlock" in it && "reads existing lines" in it }, refused.errors.joinToString())
        assertEquals(before, box.readText())
        box.deleteExisting(); reader.deleteExisting()
        put(source, "src/main/java/example/PlainBlock.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            public class PlainBlock extends Block {
                @Override
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
                    tooltip.add(Component.literal("plain"));
                }
                static Item air(Block block) { return new AirItem(block, new Item.Properties()); }
                void forward(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) { new Block().appendHoverText(stack, context, tooltip, flag); }
            }
        """.trimIndent())
        val air = run(api, source)
        assertTrue(air.errors.any { "26.1.2 AirItem keeps no block" in it }, air.errors.joinToString())
    }
}
