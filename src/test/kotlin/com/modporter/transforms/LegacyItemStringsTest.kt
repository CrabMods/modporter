// SPDX-License-Identifier: Apache-2.0
package com.modporter.transforms

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.transforms.structural.LegacyItemStrings
import com.modporter.core.transforms.structural.StructuralRefactorPass
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LegacyItemStringsTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `typed default item string contexts use the generated path helper`() {
        val project = directory.resolve("typed")
        val source = writeJava(
            project,
            "example/StringCases.java",
            """
            package example;

            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraftforge.registries.RegistryObject;

            final class StringCases {
                private Item field;
                private java.lang.String prefix;

                java.lang.String direct(Item item) {
                    // keep item string migration comment
                    return item.toString();
                }

                java.lang.String concatenated(Item item) {
                    return prefix + "[" + item + "]" + field;
                }

                java.lang.String value(Item item) {
                    return String.valueOf(item);
                }

                java.lang.String holder(
                    DeferredHolder<Item, CustomItem> deferred,
                    RegistryObject<CustomItem> legacy
                ) {
                    return deferred.get().toString() + ":" + legacy.get();
                }

                java.lang.String unrelated(Object object) {
                    return object.toString() + String.valueOf(object);
                }

                java.lang.String textual() {
                    return "item.toString() and String.valueOf(item)";
                }
            }

            class CustomItem extends Item {
                java.lang.String inherited() {
                    return this.toString() + ":" + toString();
                }
            }
            """
        )

        val changes = migrate(project)
        val migrated = source.readText()
        val helper = helper(project)

        assertTrue(changes.isNotEmpty())
        assertTrue(changes.all { it.ruleId == LegacyItemStrings.RULE_ID }, changes.toString())
        assertTrue(
            migrated.contains("$COMPAT.LegacyItemStrings.string(item)"),
            migrated
        )
        assertTrue(
            migrated.contains("$COMPAT.LegacyItemStrings.concat(item)"),
            migrated
        )
        assertTrue(
            migrated.contains("$COMPAT.LegacyItemStrings.string(deferred.get())"),
            migrated
        )
        assertTrue(
            migrated.contains("$COMPAT.LegacyItemStrings.concat(legacy.get())"),
            migrated
        )
        assertEquals(
            2,
            Regex(Regex.escape("$COMPAT.LegacyItemStrings.string(this)")).findAll(migrated).count(),
            migrated
        )
        assertFalse(migrated.contains("return String.valueOf(item);"), migrated)
        assertTrue(migrated.contains("object.toString() + String.valueOf(object)"), migrated)
        assertTrue(migrated.contains("item.toString() and String.valueOf(item)"), migrated)
        assertEquals(1, Regex("keep item string migration comment").findAll(migrated).count())
        assertTrue(helper.isRegularFile())
        assertTrue(helper.readText().contains("public static String string(Item item)"))
        assertTrue(helper.readText().contains("public static String concat(Item item)"))

        val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
        )
        assertTrue(parser.parse(migrated).isSuccessful, migrated)
        assertTrue(parser.parse(helper.readText()).isSuccessful, helper.readText())
    }

    @Test
    fun `dry run reports both source and helper then apply is idempotent`() {
        val project = directory.resolve("dry-run")
        val source = writeJava(
            project,
            "example/DryRun.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class DryRun {
                String render(Item item) {
                    return "item=" + item;
                }
            }
            """
        )
        val original = source.readText()

        val preview = migrate(project, dryRun = true)

        assertEquals(2, preview.size, preview.toString())
        assertTrue(preview.all { it.ruleId == LegacyItemStrings.RULE_ID })
        assertEquals(original, source.readText())
        assertFalse(helper(project).exists())

        val applied = migrate(project)
        assertEquals(2, applied.size, applied.toString())
        val migrated = source.readText()
        val generated = helper(project).readText()
        assertTrue(migrated.contains("$COMPAT.LegacyItemStrings.concat(item)"), migrated)

        assertTrue(migrate(project).isEmpty())
        assertEquals(migrated, source.readText())
        assertEquals(generated, helper(project).readText())
    }

    @Test
    fun `same named project Item and String types stay unrelated`() {
        val project = directory.resolve("same-name")
        val source = writeJava(
            project,
            "example/Calls.java",
            """
            package example;

            class Item {
                @Override public java.lang.String toString() { return "project-item"; }
            }
            class String {
                static java.lang.String valueOf(Item item) { return item.toString(); }
            }
            final class Calls {
                java.lang.String call(Item item) {
                    return "[" + item + "]" + String.valueOf(item) + item.toString();
                }
            }
            """
        )
        val original = source.readText()

        assertTrue(migrate(project).isEmpty())
        assertEquals(original, source.readText())
        assertFalse(helper(project).exists())
    }

    @Test
    fun `named and anonymous source Item overrides refuse atomically`() {
        val named = directory.resolve("named-override")
        writeJava(
            named,
            "example/CustomItem.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class CustomItem extends Item {
                @Override public String toString() { return "custom"; }
            }
            """
        )
        writeJava(
            named,
            "example/Use.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class Use {
                String render(Item item) { return item.toString(); }
            }
            """
        )
        assertRefused<IllegalArgumentException>(named, "complete virtual-body transport")

        val anonymous = directory.resolve("anonymous-override")
        writeJava(
            anonymous,
            "example/Use.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class Use {
                String render() {
                    Item item = new Item() {
                        @Override public String toString() { return "anonymous"; }
                    };
                    return item.toString();
                }
            }
            """
        )
        assertRefused<IllegalArgumentException>(anonymous, "Anonymous Item.toString override")
    }

    @Test
    fun `indirect super Item override refuses before any source write`() {
        val project = directory.resolve("indirect-super")
        writeJava(
            project,
            "example/BaseItem.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            class BaseItem extends Item {}
            """
        )
        writeJava(
            project,
            "example/IndirectItem.java",
            """
            package example;
            final class IndirectItem extends BaseItem {
                @Override public String toString() {
                    return super.toString();
                }
            }
            """
        )
        writeJava(
            project,
            "example/Use.java",
            """
            package example;
            final class Use {
                String render(IndirectItem item) { return item.toString(); }
            }
            """
        )

        assertRefused<IllegalStateException>(project, "invokespecial transport")
    }

    @Test
    fun `typed Item method references refuse atomically`() {
        val project = directory.resolve("method-references")
        writeJava(
            project,
            "example/References.java",
            """
            package example;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.world.item.Item;
            final class References {
                Supplier<String> bound(Item item) { return item::toString; }
                Function<Item, String> unbound() { return Item::toString; }
            }
            """
        )

        assertRefused<IllegalArgumentException>(project, "capture-preserving transport")
    }

    @Test
    fun `super method references retain the explicit refusal boundary`() {
        val forms = listOf(
            "class Parent extends Item { Supplier<String> ref() { return super::toString; } }",
            "class Parent extends Item { class Inner { Supplier<String> ref() { return Parent.super::toString; } } }"
        )
        forms.forEachIndexed { index, body ->
            val project = directory.resolve("super-reference-$index")
            writeJava(project, "example/Parent.java", "package example; import java.util.function.Supplier; import net.minecraft.world.item.Item; $body")
            assertRefused<IllegalArgumentException>(project, "capture-preserving transport")
        }
    }

    @Test
    fun `semicolon separated imports bind both values and Item ancestry`() {
        val project = directory.resolve("inline-imports")
        val file = writeJava(project, "example/Inline.java", """
            package example; /* import unrelated.Item; */ import net.minecraft.world.item.Item; import net.neoforged.neoforge.registries.DeferredHolder;
            class Inline extends Item {
                String label(DeferredHolder<Item, Item> value) { return value.get().toString(); }
            }
        """)
        assertTrue(migrate(project).isNotEmpty())
        assertTrue(file.readText().contains("$COMPAT.LegacyItemStrings.string(value.get())"), file.readText())
        assertTrue(file.readText().contains("/* import unrelated.Item; */"))
        assertTrue(migrate(project).isEmpty())
    }

    @Test
    fun `Item subclass mixins and owner qualified invocation hooks refuse`() {
        val hooks = listOf(
            "@org.spongepowered.asm.mixin.Mixin(net.minecraft.world.item.SwordItem.class) class Hook { public String toString() { return \"custom\"; } }",
            "@org.spongepowered.asm.mixin.Mixin(Use.class) class Hook { @org.spongepowered.asm.mixin.injection.Inject(method=\"render\", at=@org.spongepowered.asm.mixin.injection.At(value=\"INVOKE\", target=\"Lnet/minecraft/world/item/SwordItem;toString()Ljava/lang/String;\")) void before(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<String> callback) {} }"
        )
        hooks.forEachIndexed { index, body ->
            val project = directory.resolve("subclass-hook-$index")
            writeJava(project, "example/Use.java", "package example; class Use { String render(net.minecraft.world.item.SwordItem item) { return item.toString(); } }")
            writeJava(project, "example/Hook.java", "package example; $body")
            assertRefused<IllegalArgumentException>(project, if (index == 0) "Mixin hook" else "invocation")
        }
    }

    @Test
    fun `source string override through an opaque linked parent needs hierarchy evidence`() {
        val project = directory.resolve("linked-parent")
        writeJava(project, "example/Use.java", "package example; class Use { String render(net.minecraft.world.item.Item item) { return item.toString(); } }")
        writeJava(project, "example/MyKnife.java", """
            package example;
            class MyKnife extends vectorwing.farmersdelight.common.item.KnifeItem {
                @Override public String toString() { return "custom"; }
            }
        """)
        assertRefused<IllegalArgumentException>(project, "opaque linked parent")
    }

    @Test
    fun `Item mixin hooks and package value shadowing refuse atomically`() {
        val mixinProject = directory.resolve("mixin-hook")
        writeJava(
            mixinProject,
            "example/Use.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class Use { String render(Item item) { return item.toString(); } }
            """
        )
        writeJava(
            mixinProject,
            "example/ItemMixin.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Item.class)
            abstract class ItemMixin {
                @Inject(method = "toString")
                private void beforeString() {}
            }
            """
        )
        assertRefused<IllegalArgumentException>(mixinProject, "Mixin hook")

        val shadowProject = directory.resolve("com-shadow")
        writeJava(
            shadowProject,
            "example/Shadow.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class Shadow {
                String render(Item item, Object com) {
                    return item.toString();
                }
            }
            """
        )
        assertRefused<IllegalArgumentException>(shadowProject, "shadowed by com")
    }

    @Test
    fun `ItemLike and source subinterfaces migrate while concrete Blocks stay virtual`() {
        val project = directory.resolve("item-like-source")
        writeJava(project, "example/BaseLike.java", "package example; interface BaseLike extends net.minecraft.world.level.ItemLike {}")
        writeJava(project, "example/Container.java", "package example;\nclass Container {\ninterface BaseLike extends java.lang.Runnable {}\n}\n")
        val source = writeJava(
            project,
            "example/ItemLikeCases.java",
            """
            package example;

            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredHolder;

            interface LocalLike extends java.lang.Runnable, BaseLike {}

            final class ItemLikeCases {
                String direct(ItemLike input) {
                    // keep ItemLike migration comment
                    return input.toString();
                }

                String concatenated(LocalLike input) {
                    return "[" + input + "]";
                }

                String value(LocalLike input) {
                    return String.valueOf(input);
                }

                String deferred(DeferredHolder<ItemLike, ItemLike> holder) {
                    return holder.get().toString() + ":" + holder.get();
                }

                String block(Block block) {
                    return block.toString() + ":" + String.valueOf(block) + ":[" + block + "]";
                }

                String textual() {
                    return "input.toString() and String.valueOf(input)";
                }
            }
            """
        )

        val original = source.readText()
        val preview = migrate(project, dryRun = true)
        assertTrue(preview.isNotEmpty())
        assertEquals(original, source.readText())
        assertFalse(helper(project).exists())

        val changes = migrate(project)
        val migrated = source.readText()

        assertTrue(changes.isNotEmpty())
        assertTrue(changes.all { it.ruleId == LegacyItemStrings.RULE_ID })
        assertTrue(migrated.contains("$COMPAT.LegacyItemStrings.string(input)"), migrated)
        assertTrue(migrated.contains("$COMPAT.LegacyItemStrings.concat(input)"), migrated)
        assertTrue(migrated.contains("$COMPAT.LegacyItemStrings.string(holder.get())"), migrated)
        assertTrue(migrated.contains("$COMPAT.LegacyItemStrings.concat(holder.get())"), migrated)
        assertTrue(migrated.contains("block.toString()"), migrated)
        assertTrue(migrated.contains("String.valueOf(block)"), migrated)
        assertTrue(migrated.contains("+ block +"), migrated)
        assertFalse(migrated.contains("LegacyItemStrings.string(block)"), migrated)
        assertFalse(migrated.contains("LegacyItemStrings.concat(block)"), migrated)
        assertTrue(migrated.contains("// keep ItemLike migration comment"), migrated)
        assertTrue(migrated.contains("input.toString() and String.valueOf(input)"), migrated)
        val generated = helper(project).readText()
        assertTrue(generated.contains("public static String string(ItemLike value)"))
        assertTrue(generated.contains("public static String concat(ItemLike value)"))
        assertTrue(generated.contains("value instanceof Block block"))
        assertFalse(generated.contains(".asItem("), generated)
        assertTrue(migrate(project).isEmpty())
    }

    @Test
    fun `typed ItemLike method references refuse atomically`() {
        val forms = listOf(
            "Supplier<String> ref(ItemLike value) { return value::toString; }",
            "Function<ItemLike, String> ref() { return ItemLike::toString; }",
            "Function<LocalLike, String> ref() { return LocalLike::toString; }"
        )
        forms.forEachIndexed { index, body ->
            val project = directory.resolve("item-like-reference-$index")
            writeJava(
                project,
                "example/References.java",
                """
                package example;
                import java.util.function.Function;
                import java.util.function.Supplier;
                import net.minecraft.world.level.ItemLike;
                interface LocalLike extends ItemLike {}
                final class References { $body }
                """
            )
            assertRefused<IllegalArgumentException>(project, "capture-preserving transport")
        }
    }

    @Test
    fun `source Block override gates only when an ItemLike union site is transported`() {
        val blockOnly = directory.resolve("block-override-static-only")
        val blockSource = writeJava(
            blockOnly,
            "example/CustomBlock.java",
            """
            package example;
            import net.minecraft.world.level.block.Block;
            final class CustomBlock extends Block {
                @Override public String toString() { return "custom-block"; }
            }
            """
        )
        val staticUse = writeJava(
            blockOnly,
            "example/Use.java",
            """
            package example;
            import net.minecraft.world.level.block.Block;
            final class Use { String render(Block block) { return block.toString(); } }
            """
        )
        val blockOriginal = blockSource.readText()
        val useOriginal = staticUse.readText()

        assertTrue(migrate(blockOnly).isEmpty())
        assertEquals(blockOriginal, blockSource.readText())
        assertEquals(useOriginal, staticUse.readText())
        assertFalse(helper(blockOnly).exists())

        val union = directory.resolve("block-override-union")
        writeJava(
            union,
            "example/CustomBlock.java",
            """
            package example;
            import net.minecraft.world.level.block.Block;
            final class CustomBlock extends Block {
                @Override public String toString() { return "custom-block"; }
            }
            """
        )
        writeJava(
            union,
            "example/Use.java",
            """
            package example;
            import net.minecraft.world.level.ItemLike;
            final class Use { String render(ItemLike value) { return value.toString(); } }
            """
        )

        assertRefused<IllegalArgumentException>(union, "Source Block.toString override")
    }

    @Test
    fun `foreign generated helper collision refuses before changing callers`() {
        val project = directory.resolve("collision")
        val caller = writeJava(
            project,
            "example/Use.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            final class Use { String render(Item item) { return item.toString(); } }
            """
        )
        val original = caller.readText()
        val helper = helper(project)
        helper.parent.createDirectories()
        helper.writeText(
            "// foreign helper\npackage $COMPAT; public final class LegacyItemStrings {}\n"
        )
        val foreign = helper.readText()

        val failure = assertFailsWith<IllegalArgumentException> { migrate(project) }

        assertTrue(failure.message.orEmpty().contains("collides with an edited input"))
        assertEquals(original, caller.readText())
        assertEquals(foreign, helper.readText())
    }

    @Test
    fun `emitted helper matches old path strings on target full ids and preserves evaluation`() {
        val oldProject = directory.resolve("runtime-old")
        val targetProject = directory.resolve("runtime-target")
        val probe = runtimeProbeSource()
        writeJava(oldProject, "example/Probe.java", probe)
        writeJava(targetProject, "example/Probe.java", probe)
        writeSdk(oldProject, target = false)
        writeSdk(targetProject, target = true)
        writeRuntime(oldProject)

        val changes = migrate(targetProject)
        writeRuntime(targetProject)

        assertTrue(changes.isNotEmpty())
        assertTrue(changes.all { it.ruleId == LegacyItemStrings.RULE_ID })
        val targetSource = targetProject.resolve("src/main/java/example/Probe.java").readText()
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.string(receiver())"), targetSource)
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.concat(receiver())"), targetSource)
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.string(value)"), targetSource)
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.concat(value)"), targetSource)
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.concat(output)"), targetSource)
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.string(holder.get())"), targetSource)
        assertTrue(targetSource.contains("$COMPAT.LegacyItemStrings.concat(holder.get())"), targetSource)
        assertTrue(targetSource.contains("return block.toString();"), targetSource)
        assertTrue(targetSource.contains("return String.valueOf(block);"), targetSource)
        assertFalse(targetSource.contains("LegacyItemStrings.string(block)"), targetSource)
        assertFalse(targetSource.contains("LegacyItemStrings.concat(block)"), targetSource)
        assertTrue(
            oldProject.resolve("sdk-src/net/minecraft/world/item/Item.java").readText().contains(
                "return BuiltInRegistries.ITEM.getKey(this).getPath();"
            )
        )
        assertTrue(
            targetProject.resolve("sdk-src/net/minecraft/world/item/Item.java").readText().contains(
                "return BuiltInRegistries.ITEM.getKey(this).toString();"
            )
        )

        val oldResult = compileAndInvoke(oldProject, "runParity")
        val targetResult = compileAndInvoke(targetProject, "runParity")

        assertEquals(oldResult, targetResult)
        assertEquals(
            "widget|<widget>|widget|air|child|widget!:rt|<widget!>:rt|null|<null>|null|npe|" +
                "widget|<widget>|widget|potato_puring|widget:widget|custom|<custom>|custom|" +
                "Block{modid:granite}|<Block{modid:granite}>|Block{modid:granite}|" +
                "Block{modid:granite}|<Block{modid:granite}>|Block{modid:granite}|" +
                "Block{minecraft:air}|<Block{minecraft:air}>|Block{minecraft:air}|npe|<null>|null",
            targetResult
        )
        val overrideGuard = compileAndInvoke(targetProject, "guardOverride")
        assertTrue(overrideGuard.contains("external.OverrideItem"), overrideGuard)
        assertTrue(overrideGuard.contains("external.OverrideBlock"), overrideGuard)
        assertFalse(overrideGuard.contains("miss-"), overrideGuard)
    }

    private fun migrate(project: Path, dryRun: Boolean = false) =
        LegacyItemStrings.migrate(
            StructuralRefactorPass(),
            project,
            { COMPAT },
            dryRun
        )

    private inline fun <reified T : Throwable> assertRefused(
        project: Path,
        message: String
    ) {
        val before = sourceFiles(project).associateWith { it.readText() }
        val failure = assertFailsWith<T> { migrate(project) }
        assertTrue(failure.message.orEmpty().contains(message), failure.message.orEmpty())
        before.forEach { (file, text) -> assertEquals(text, file.readText(), file.toString()) }
        assertFalse(helper(project).exists())
    }

    private fun helper(project: Path): Path = project.resolve(
        "src/main/java/${COMPAT.replace('.', '/')}/LegacyItemStrings.java"
    )

    private fun sourceFiles(project: Path): List<Path> {
        val root = project.resolve("src/main/java")
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { paths ->
            paths.filter { it.toString().endsWith(".java") }.sorted().toList()
        }
    }

    private fun writeJava(project: Path, relative: String, source: String): Path {
        val file = project.resolve("src/main/java").resolve(relative)
        file.parent.createDirectories()
        file.writeText(source.trimIndent() + "\n")
        return file
    }

    private fun writeAuxiliaryJava(
        project: Path,
        sourceRoot: String,
        relative: String,
        source: String
    ): Path {
        val file = project.resolve(sourceRoot).resolve(relative)
        file.parent.createDirectories()
        file.writeText(source.trimIndent() + "\n")
        return file
    }

    private fun runtimeProbeSource() = """
        package example;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.level.ItemLike;
        import net.minecraft.world.level.block.Block;
        import net.neoforged.neoforge.registries.DeferredHolder;

        public final class Probe {
            private static final StringBuilder LOG = new StringBuilder();
            private static Item current;

            public static String explicit(Item item) {
                return item.toString();
            }

            public static String concat(Item item) {
                return "<" + item + ">";
            }

            public static String value(Item item) {
                return String.valueOf(item);
            }

            public static String likeExplicit(ItemLike value) {
                return value.toString();
            }

            public static String likeConcat(ItemLike value) {
                return "<" + value + ">";
            }

            public static String likeValue(ItemLike value) {
                return String.valueOf(value);
            }

            public static String furPuring(ItemLike input, ItemLike output) {
                return output + "_puring";
            }

            public static String deferred(DeferredHolder<Object, ItemLike> holder) {
                return holder.get().toString() + ":" + holder.get();
            }

            public static String blockExplicit(Block block) {
                return block.toString();
            }

            public static String blockConcat(Block block) {
                return "<" + block + ">";
            }

            public static String blockValue(Block block) {
                return String.valueOf(block);
            }

            private static Item receiver() {
                LOG.append("r");
                return current;
            }

            private static String tag() {
                LOG.append("t");
                return "!";
            }

            public static String ordered(Item item) {
                current = item;
                LOG.setLength(0);
                return receiver().toString() + tag() + ":" + LOG;
            }

            public static String concatOrdered(Item item) {
                current = item;
                LOG.setLength(0);
                return "<" + receiver() + tag() + ">:" + LOG;
            }
        }
    """
    private fun writeSdk(project: Path, target: Boolean) {
        val itemBody = if (target) {
            "return BuiltInRegistries.ITEM.getKey(this).toString();"
        } else {
            "return BuiltInRegistries.ITEM.getKey(this).getPath();"
        }
        val blockBody = if (target) {
            "return BuiltInRegistries.BLOCK.isRegistered(this) ? \"Block{\" + BuiltInRegistries.BLOCK.getKey(this) + \"}\" : \"Block{[unregistered]}\";"
        } else {
            "return \"Block{\" + BuiltInRegistries.BLOCK.getKey(this) + \"}\";"
        }
        writeAuxiliaryJava(
            project,
            "sdk-src",
            "net/minecraft/resources/ResourceLocation.java",
            """
            package net.minecraft.resources;
            public final class ResourceLocation {
                private final String namespace;
                private final String path;
                public ResourceLocation(String namespace, String path) {
                    this.namespace = namespace;
                    this.path = path;
                }
                public String getPath() { return path; }
                @Override public String toString() { return namespace + ":" + path; }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "sdk-src",
            "net/minecraft/core/registries/BuiltInRegistries.java",
            """
            package net.minecraft.core.registries;
            import java.util.IdentityHashMap;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            public final class BuiltInRegistries {
                public static final ItemRegistry ITEM = new ItemRegistry();
                public static final BlockRegistry BLOCK = new BlockRegistry();
                public static final class ItemRegistry {
                    private final IdentityHashMap<Item, ResourceLocation> keys = new IdentityHashMap<>();
                    public void register(Item item, ResourceLocation key) { keys.put(item, key); }
                    public ResourceLocation getKey(Item item) {
                        return keys.getOrDefault(item, new ResourceLocation("minecraft", "air"));
                    }
                }
                public static final class BlockRegistry {
                    private final IdentityHashMap<Block, ResourceLocation> keys = new IdentityHashMap<>();
                    public void register(Block block, ResourceLocation key) { keys.put(block, key); }
                    public boolean isRegistered(Block block) { return keys.containsKey(block); }
                    public ResourceLocation getKey(Block block) {
                        return keys.getOrDefault(block, new ResourceLocation("minecraft", "air"));
                    }
                }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "sdk-src",
            "net/minecraft/world/level/ItemLike.java",
            """
            package net.minecraft.world.level;
            import net.minecraft.world.item.Item;
            public interface ItemLike {
                Item asItem();
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "sdk-src",
            "net/minecraft/world/item/Item.java",
            """
            package net.minecraft.world.item;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.world.level.ItemLike;
            public class Item implements ItemLike {
                public int asItemCalls;
                @Override public Item asItem() {
                    asItemCalls++;
                    throw new AssertionError("ItemLike helper called Item.asItem()");
                }
                @Override public String toString() {
                    $itemBody
                }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "sdk-src",
            "net/minecraft/world/level/block/Block.java",
            """
            package net.minecraft.world.level.block;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.ItemLike;
            public class Block implements ItemLike {
                public int asItemCalls;
                public int stringCalls;
                @Override public Item asItem() {
                    asItemCalls++;
                    throw new AssertionError("ItemLike helper called Block.asItem()");
                }
                @Override public String toString() {
                    stringCalls++;
                    $blockBody
                }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "sdk-src",
            "net/neoforged/neoforge/registries/DeferredHolder.java",
            """
            package net.neoforged.neoforge.registries;
            public final class DeferredHolder<R, T extends R> {
                private final T value;
                public int getCalls;
                public DeferredHolder(T value) { this.value = value; }
                public T get() {
                    getCalls++;
                    return value;
                }
            }
            """
        )
    }
    private fun writeRuntime(project: Path) {
        writeAuxiliaryJava(
            project,
            "runtime-src",
            "external/ChildItem.java",
            """
            package external;
            public final class ChildItem extends net.minecraft.world.item.Item {}
            """
        )
        writeAuxiliaryJava(
            project,
            "runtime-src",
            "external/OverrideItem.java",
            """
            package external;
            public final class OverrideItem extends net.minecraft.world.item.Item {
                @Override public String toString() { return "external-item"; }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "runtime-src",
            "external/OverrideBlock.java",
            """
            package external;
            public final class OverrideBlock extends net.minecraft.world.level.block.Block {
                @Override public String toString() { return "external-block"; }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "runtime-src",
            "external/NonItemLike.java",
            """
            package external;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.ItemLike;
            public final class NonItemLike implements ItemLike {
                private final String text;
                private final boolean nullString;
                public int asItemCalls;
                public int stringCalls;
                public NonItemLike(String text, boolean nullString) {
                    this.text = text;
                    this.nullString = nullString;
                }
                @Override public Item asItem() {
                    asItemCalls++;
                    throw new AssertionError("ItemLike helper called NonItemLike.asItem()");
                }
                @Override public String toString() {
                    stringCalls++;
                    return nullString ? null : text;
                }
            }
            """
        )
        writeAuxiliaryJava(
            project,
            "runtime-src",
            "example/Driver.java",
            """
            package example;

            import external.ChildItem;
            import external.NonItemLike;
            import external.OverrideBlock;
            import external.OverrideItem;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredHolder;

            public final class Driver {
                public static String runParity() {
                    Item registered = new Item();
                    Item potato = new Item();
                    Item child = new ChildItem();
                    Item unregistered = new Item();
                    BuiltInRegistries.ITEM.register(
                        registered,
                        new ResourceLocation("modid", "widget")
                    );
                    BuiltInRegistries.ITEM.register(
                        potato,
                        new ResourceLocation("minecraft", "potato")
                    );
                    BuiltInRegistries.ITEM.register(
                        child,
                        new ResourceLocation("other", "child")
                    );

                    Block registeredBlock = new Block();
                    Block unregisteredBlock = new Block();
                    BuiltInRegistries.BLOCK.register(
                        registeredBlock,
                        new ResourceLocation("modid", "granite")
                    );

                    DeferredHolder<Object, ItemLike> deferred =
                        new DeferredHolder<>(registered);
                    NonItemLike custom = new NonItemLike("custom", false);
                    NonItemLike nullString = new NonItemLike("ignored", true);

                    String directNull;
                    try {
                        Probe.explicit(null);
                        directNull = "miss";
                    } catch (NullPointerException expected) {
                        directNull = "npe";
                    }
                    String likeDirectNull;
                    try {
                        Probe.likeExplicit(null);
                        likeDirectNull = "miss";
                    } catch (NullPointerException expected) {
                        likeDirectNull = "npe";
                    }

                    String customDirect = Probe.likeExplicit(custom);
                    String customConcat = Probe.likeConcat(custom);
                    String customValue = Probe.likeValue(custom);
                    if (custom.stringCalls != 3 || custom.asItemCalls != 0)
                        throw new AssertionError("custom ItemLike calls: " + custom.stringCalls + "/" + custom.asItemCalls);

                    String nullDirect = Probe.likeExplicit(nullString);
                    String nullConcat = Probe.likeConcat(nullString);
                    String nullValue = Probe.likeValue(nullString);
                    if (nullDirect != null || nullValue != null || !"<null>".equals(nullConcat) ||
                        nullString.stringCalls != 3 || nullString.asItemCalls != 0)
                        throw new AssertionError("null-return ItemLike contract");

                    String deferredValue = Probe.deferred(deferred);
                    if (deferred.getCalls != 2)
                        throw new AssertionError("deferred get calls: " + deferred.getCalls);

                    if (registered.asItemCalls != 0 || potato.asItemCalls != 0 ||
                        child.asItemCalls != 0 || unregistered.asItemCalls != 0 ||
                        registeredBlock.asItemCalls != 0 || unregisteredBlock.asItemCalls != 0)
                        throw new AssertionError("ItemLike helper invoked asItem()");

                    return String.join(
                        "|",
                        Probe.explicit(registered),
                        Probe.concat(registered),
                        Probe.value(registered),
                        Probe.explicit(unregistered),
                        Probe.explicit(child),
                        Probe.ordered(registered),
                        Probe.concatOrdered(registered),
                        Probe.value(null),
                        Probe.concat(null),
                        String.valueOf((Item) null),
                        directNull,
                        Probe.likeExplicit(registered),
                        Probe.likeConcat(registered),
                        Probe.likeValue(registered),
                        Probe.furPuring(registered, potato),
                        deferredValue,
                        customDirect,
                        customConcat,
                        customValue,
                        Probe.blockExplicit(registeredBlock),
                        Probe.blockConcat(registeredBlock),
                        Probe.blockValue(registeredBlock),
                        Probe.likeExplicit(registeredBlock),
                        Probe.likeConcat(registeredBlock),
                        Probe.likeValue(registeredBlock),
                        Probe.likeExplicit(unregisteredBlock),
                        Probe.likeConcat(unregisteredBlock),
                        Probe.likeValue(unregisteredBlock),
                        likeDirectNull,
                        Probe.likeConcat(null),
                        Probe.likeValue(null)
                    );
                }

                public static String guardOverride() {
                    String item;
                    String block;
                    try {
                        ItemLike value = new OverrideItem();
                        Probe.likeExplicit(value);
                        item = "miss-item";
                    } catch (IllegalStateException expected) {
                        item = expected.getMessage();
                    }
                    try {
                        ItemLike value = new OverrideBlock();
                        Probe.likeExplicit(value);
                        block = "miss-block";
                    } catch (IllegalStateException expected) {
                        block = expected.getMessage();
                    }
                    return item + "|" + block;
                }
            }
            """
        )
    }
    private fun compileAndInvoke(project: Path, method: String): String {
        val classes = project.resolve("classes").also { it.createDirectories() }
        val sources = listOf("src/main/java", "sdk-src", "runtime-src")
            .map(project::resolve)
            .filter(Files::isDirectory)
            .flatMap { root ->
                Files.walk(root).use { paths ->
                    paths.filter { it.toString().endsWith(".java") }.sorted().toList()
                }
            }
        val errors = ByteArrayOutputStream()
        val arguments = buildList {
            add("--release")
            add("17")
            add("-encoding")
            add("UTF-8")
            add("-d")
            add(classes.toString())
            addAll(sources.map(Path::toString))
        }
        val result = ToolProvider.getSystemJavaCompiler().run(
            null,
            errors,
            errors,
            *arguments.toTypedArray()
        )
        assertEquals(0, result, errors.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.Driver").getMethod(method).invoke(null) as String
        }
    }

    private companion object {
        const val COMPAT = "com.modporter.generated.example.compat"
    }
}
