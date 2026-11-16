package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.*
import com.modporter.rules.neoforge1211to2612.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RulePackTest {
    @TempDir lateinit var temp: Path
    private fun plan() = MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2"))
    private fun context() = MigrationEngine.context(plan(), allowExperimental = true)
    private fun put(root: Path, path: String, text: String): Path = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text) }
    private fun fixture(): Path = temp.resolve("input").createDirectories().also { root ->
        put(root, "build.gradle", """
            plugins { id 'net.neoforged.moddev' version '2.0.140' }
            java.toolchain.languageVersion = JavaLanguageVersion.of(21)
            archivesBaseName = 'example'
            jar { manifest { attributes(["Specification-Title": archivesBaseName]) } }
            def documentation = "JavaLanguageVersion.of(21)"
            neoForge {
                version = project.neo_version
                parchment { minecraftVersion = "1.21.1"; mappingsVersion = "2024.11.17" }
                runs { data { data() } }
            }
            unrelated { parchment { keepMe = true }; data() }
            tasks.withType(JavaCompile).configureEach {
                options.release = 21
            }
            unrelatedCompiler {
                options.release = 21
            }
        """.trimIndent())
        put(root, "gradle.properties", "minecraft_version=1.21.1\nneo_version=21.1.230\norg.gradle.java.home=C:\\old-host\nmod_version=1.21.1-1.0\nmod_id=example\n")
        put(root, "gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n")
        put(root, "src/main/java/example/Example.java", "package example; public class Example {}")
    }

    @Test fun `new route needs explicit experimental execution and planned routes cannot use that flag`() {
        assertEquals(RouteStatus.EXPERIMENTAL, plan().steps.single().status)
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan()) }
        assertTrue(context().allowExperimental)
        val planned = plan().copy(steps = plan().steps.map { it.copy(status = RouteStatus.PLANNED) })
        assertFailsWith<IllegalArgumentException> { planned.requireExecutable(allowExperimental = true) }
    }

    @Test fun `Java 25 front end accepts constructor prologues unnamed variables and exact printed reparse`() {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val source = """
            class Parent { Parent(int n) {} }
            class Child extends Parent {
                Child() { int value = 3; super(value); }
                void run() { try { throw new Exception(); } catch (Exception _) {} }
            }
        """.trimIndent()
        val parsed = parser.parse(source)
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString())
        val unit = LexicalPreservingPrinter.setup(parsed.result.orElseThrow())
        val printed = LexicalPreservingPrinter.print(unit)
        assertEquals(source, printed)
        assertTrue(parser.parse(printed).isSuccessful)
    }

    @Test fun `build profile rewrites SDK toolchain and exact configuration blocks without editing documentation`() {
        val source = fixture()
        val pass = Neo2612BuildPass(context())
        val before = source.resolve("build.gradle").readText()
        val preview = pass.analyze(source)
        assertTrue(preview.errors.isEmpty(), preview.errors.joinToString())
        assertEquals(before, source.resolve("build.gradle").readText())
        val result = pass.apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = source.resolve("build.gradle").readText()
        assertTrue(build.contains("version '2.0.148'"))
        assertTrue(build.contains("JavaLanguageVersion.of(25)"))
        assertTrue(build.contains("documentation = \"JavaLanguageVersion.of(21)\""))
        assertTrue(build.contains("unrelated { parchment { keepMe = true }; data() }"))
        assertFalse(build.contains("mappingsVersion"))
        assertTrue(build.contains("options.release = 25"), build)
        assertTrue(build.contains("unrelatedCompiler {\n    options.release = 21\n}"), build)
        assertTrue(build.contains("clientData()"))
        assertTrue(build.contains("base.archivesName"))
        assertTrue(build.contains("\"Specification-Title\": base.archivesName.get()"))
        val properties = source.resolve("gradle.properties").readText()
        assertTrue(properties.contains("minecraft_version=26.1.2"))
        assertTrue(properties.contains("neo_version=26.1.2.126"))
        assertTrue(properties.contains("mod_version=26.1.2-1.0"))
        assertFalse(properties.contains("org.gradle.java.home"))
        val wrapper = source.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-9.2.1-bin.zip"))
        assertTrue(wrapper.contains("distributionSha256Sum=${context().target.gradleDistributionSha256}"))
        assertEquals(0, pass.apply(source).changeCount)
    }

    @Test fun `broken source aborts the versioned engine before any writes`() {
        val source = fixture()
        put(source, "src/main/java/example/Example.java", "class Example { void broken( }")
        val before = source.resolve("build.gradle").readText()
        val result = MigrationEngine.run(source, context(), PipelineOptions(offline = true))
        assertTrue(result.totalErrors > 0)
        assertEquals(1, result.passResults.size)
        assertEquals(before, source.resolve("build.gradle").readText())
    }

    @Test fun `resources add item definitions preserve fractional formats and update metadata without changing source models`() {
        val source = fixture()
        val model = put(source, "src/main/resources/assets/example/models/item/wand.json", """{"parent":"minecraft:item/generated","textures":{"layer0":"example:item/wand"}}""")
        val before = model.readText()
        source.resolve("src/main/resources/data/example").createDirectories()
        put(source, "src/main/resources/pack.mcmeta", """{"pack":{"pack_format":48,"description":"Original","supported_formats":[34,48]}}""")
        put(source, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="MIT"
            [[mods]]
            modId="example"
            version="1.21.1-1.0"
            authors="Original Author"
            [[dependencies.example]]
            modId="minecraft"
            versionRange="[1.21.1,1.22)"
        """.trimIndent())
        val pass = Neo2612ResourcesPass(context())
        val result = pass.apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(before, model.readText())
        val definition = Json.parseToJsonElement(source.resolve("src/main/resources/assets/example/items/wand.json").readText()).jsonObject
        assertEquals("example:item/wand", definition.getValue("model").jsonObject.getValue("model").jsonPrimitive.content)
        val pack = Json.parseToJsonElement(source.resolve("src/main/resources/pack.mcmeta").readText()).jsonObject.getValue("pack").jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive(84), JsonPrimitive(0))), pack["min_format"])
        assertEquals(JsonArray(listOf(JsonPrimitive(101), JsonPrimitive(1))), pack["max_format"])
        assertFalse("pack_format" in pack)
        val toml = source.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(toml.contains("authors=\"Original Author\""))
        assertTrue(toml.contains("versionRange=\"[26.1.2]\""))
        assertTrue(toml.contains("version=\"26.1.2-1.0\""))
        assertFalse(toml.contains("modLoader"))
        assertEquals(0, pass.apply(source).changeCount)
    }

    @Test fun `unconverted item predicates fail without emitting misleading static definitions`() {
        val source = fixture()
        val model = put(source, "src/main/resources/assets/example/models/item/wand.json", """{"overrides":[{"predicate":{"pull":1},"model":"example:item/pulled"}]}""")
        val before = model.readText()
        val result = Neo2612ResourcesPass(context()).apply(source)
        assertTrue(result.errors.isNotEmpty())
        assertEquals(before, model.readText())
        assertFalse(source.resolve("src/main/resources/assets/example/items/wand.json").exists())
    }

    @Test fun `project copy keeps source packages named build and excludes generated outputs and worlds`() {
        val source = fixture()
        put(source, "build/old.jar", "old")
        put(source, "run/saves/world/level.dat", "original world")
        put(source, ".gradle/cache", "old")
        put(source, "src/main/java/example/build/Source.java", "package example.build; class Source {}")
        val output = temp.resolve("output")
        ProjectCopy.copy(source, output)
        assertFalse(output.resolve("build").exists())
        assertFalse(output.resolve("run").exists())
        assertTrue(output.resolve("src/main/java/example/build/Source.java").exists())
        assertEquals("original world", source.resolve("run/saves/world/level.dat").readText())
        assertFailsWith<IllegalArgumentException> { ProjectCopy.copy(source, source.resolve("nested")) }
        assertFailsWith<IllegalArgumentException> { ProjectCopy.copy(source, output) }
    }

    @Test fun `standalone validation builds do not override the source mod platform`() {
        val source = fixture()
        put(source, "validation/build.gradle", "plugins { id 'net.neoforged.moddev' version '2.0.140' }")
        put(source, "validation/src/main/java/Validation.java", "class Validation {}")
        put(source, "validation/build/old.jar", "old validation output")
        val facts = com.modporter.platforms.ProjectInspector.inspect(source)
        assertEquals(1, facts.modules.size)
        assertEquals(PlatformCoordinate("neoforge", "1.21.1"), facts.resolve())
        val output = temp.resolve("with-validation")
        ProjectCopy.copy(source, output)
        assertTrue(output.resolve("validation/src/main/java/Validation.java").exists())
        assertFalse(output.resolve("validation/build").exists())
    }

    @Test fun `API type aliases use source bindings and retain shadowing values and documentation`() {
        val source = fixture()
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation parse(String value) { return new ResourceLocation(); }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Usage.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            class Factory { void parse(String value) {} }
            class Usage {
                String documentation = "ResourceLocation.parse is documented here";
                ResourceLocation field;
                java.util.Map<ResourceLocation, ResourceLocation> indexed;
                ResourceLocation create() { return ResourceLocation.parse("example:id"); }
                void shadow(Factory ResourceLocation) { ResourceLocation.parse("unchanged"); }
                java.util.function.Function<ResourceLocation, String> reference() { return ResourceLocation::toString; }
                java.util.function.Function<ResourceLocation, String> referenceCollision(Factory Identifier) { return ResourceLocation::toString; }
                void boundReference(Factory ResourceLocation) { java.util.function.Consumer<String> handler = ResourceLocation::parse; }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("import net.minecraft.resources.Identifier;"))
        assertTrue(output.contains("Identifier create() { return Identifier.parse"))
        assertTrue(output.contains("Identifier field;"), output)
        assertTrue(output.contains("java.util.Map<Identifier, Identifier> indexed;"), output)
        assertTrue(output.contains("void shadow(Factory ResourceLocation) { ResourceLocation.parse(\"unchanged\"); }"))
        assertTrue(output.contains("\"ResourceLocation.parse is documented here\""))
        assertTrue(output.contains("return Identifier::toString;"), output)
        assertTrue(output.contains("return net.minecraft.resources.Identifier::toString;"), output)
        assertTrue(output.contains("handler = ResourceLocation::parse;"), output)
    }

    @Test fun `API ownership failure preserves all Java files instead of applying partial aliases`() {
        val source = fixture()
        val file = put(source, "src/main/java/example/Unbound.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            class Unbound { ResourceLocation id; }
        """.trimIndent())
        val before = file.readText()
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isNotEmpty())
        assertEquals(before, file.readText())
    }

    @Test fun `wildcard imports and colliding target names retain each source symbol identity`() {
        val source = fixture()
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation parse(String value) { return new ResourceLocation(); }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Usage.java", """
            package example;
            import net.minecraft.resources.*;
            class Identifier { }
            class Usage {
                Identifier local;
                ResourceLocation create() { return ResourceLocation.parse("example:id"); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("Identifier local;"))
        assertTrue(output.contains("net.minecraft.resources.Identifier create()"))
        assertTrue(output.contains("return net.minecraft.resources.Identifier.parse"))
    }

    @Test fun `NBT getter migration preserves old defaults and leaves unrelated methods intact`() {
        val source = fixture()
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/nbt/CompoundTag.java", """
            package net.minecraft.nbt;
            public class CompoundTag {
                public boolean getBoolean(String key) { return false; }
                public int getInt(String key) { return 0; }
                public CompoundTag getCompound(String key) { return new CompoundTag(); }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Tags.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            class Custom { boolean getBoolean(String key) { return true; } }
            class Tags {
                boolean enabled(CompoundTag tag) { return tag.getBoolean("enabled"); }
                int count(CompoundTag tag) { return tag.getInt("count"); }
                CompoundTag nested(CompoundTag tag) { return tag.getCompound("nested"); }
                boolean other(Custom value) { return value.getBoolean("unchanged"); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        assertTrue(text.contains("tag.getBooleanOr(\"enabled\", false)"))
        assertTrue(text.contains("tag.getIntOr(\"count\", 0)"))
        assertTrue(text.contains("tag.getCompoundOrEmpty(\"nested\")"))
        assertTrue(text.contains("value.getBoolean(\"unchanged\")"))
    }

    @Test fun `item registry factories pass the actual registration identifier into properties`() {
        val source = fixture()
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item { public Item(Properties p) {} public static class Properties {} }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            import java.util.function.Supplier;
            public class DeferredRegister<T> { public <I extends T> I register(String id, Supplier<? extends I> factory) { return factory.get(); } }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Items.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Items {
                static DeferredRegister<Item> ITEMS;
                static Item STONE = ITEMS.register("stone", () -> new Item(new Item.Properties()));
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        assertTrue(text.contains("modporterRegistrationId -> new Item"), text)
        assertTrue(text.contains("new Item.Properties().setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, modporterRegistrationId))"), text)
    }

    @Test fun `single custom item predicates keep the source callback and encode the same threshold`() {
        val source = fixture()
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return new ResourceLocation(); }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; public class ClientLevel {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/client/renderer/item/ItemPropertyFunction.java", """
            package net.minecraft.client.renderer.item;
            public interface ItemPropertyFunction {
                float call(net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed);
            }
        """.trimIndent())
        put(api, "net/minecraft/client/renderer/item/ItemProperties.java", """
            package net.minecraft.client.renderer.item;
            public class ItemProperties {
                public static void register(net.minecraft.world.item.Item item, net.minecraft.resources.ResourceLocation id, ItemPropertyFunction function) {}
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Visuals.java", """
            package example;
            import net.minecraft.client.renderer.item.ItemProperties;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            class Visuals {
                static final String MODID = "example";
                static ResourceLocation loc(String name) { return ResourceLocation.fromNamespaceAndPath(MODID, name); }
                static void setup(Item item) { ItemProperties.register(item, loc("state"), (stack, world, entity, seed) -> 1.0F); }
            }
        """.trimIndent())
        put(source, "src/main/resources/assets/example/models/item/wand.json", """{
            "parent":"minecraft:item/generated",
            "overrides":[{"predicate":{"example:state":1},"model":"example:item/active"}]
        }""")
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val visuals = Neo2612ItemVisuals()
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }, visuals).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(setOf("example:state"), visuals.properties)
        assertTrue(file.readText().contains("LegacyItemVisuals.registerProperty"))
        assertTrue(file.readText().contains("(stack, world, entity, seed) -> 1.0F"))
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java").exists())
        val resources = Neo2612ResourcesPass(context(), visuals).apply(source)
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val model = Json.parseToJsonElement(source.resolve("src/main/resources/assets/example/items/wand.json").readText()).jsonObject.getValue("model").jsonObject
        assertEquals("minecraft:range_dispatch", model.getValue("type").jsonPrimitive.content)
        assertEquals("example:state", model.getValue("id").jsonPrimitive.content)
        assertEquals(1.0F, model.getValue("entries").jsonArray.single().jsonObject.getValue("threshold").jsonPrimitive.float)
    }

    @Test fun `item use and append-only tooltips migrate without dropping held stack or tooltip expressions`() {
        val source = fixture()
        val api = itemApi()
        val file = put(source, "src/main/java/example/Wand.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResultHolder;
            import net.minecraft.network.chat.Component;
            import java.util.List;
            class Wand extends Item {
                public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    ItemStack stack = player.getItemInHand(hand);
                    return level.isClientSide ? InteractionResultHolder.fail(stack) : InteractionResultHolder.success(stack);
                }
                public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> lines, TooltipFlag flag) {
                    lines.add(Component.literal("preserved"));
                }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        assertTrue(text.contains("net.minecraft.world.InteractionResult use("), text)
        assertTrue(text.contains("level.isClientSide()"), text)
        assertTrue(text.contains("net.minecraft.world.InteractionResult.FAIL"), text)
        assertTrue(text.contains("net.minecraft.world.InteractionResult.SUCCESS.heldItemTransformedTo(stack)"), text)
        assertTrue(text.contains("net.minecraft.world.item.component.TooltipDisplay modporterTooltipDisplay"), text)
        assertTrue(text.contains("java.util.function.Consumer<net.minecraft.network.chat.Component> lines"), text)
        assertTrue(text.contains("lines.accept(Component.literal(\"preserved\"))"), text)
        assertFalse(text.contains("import net.minecraft.world.InteractionResultHolder;"))
    }

    @Test fun `non-success stack evaluation refuses the entire Java pass`() {
        val source = fixture()
        val api = itemApi()
        val file = put(source, "src/main/java/example/Unsafe.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResultHolder;
            class Unsafe extends Item {
                public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    return InteractionResultHolder.fail(new ItemStack());
                }
            }
        """.trimIndent())
        val before = file.readText()
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isNotEmpty())
        assertEquals(before, file.readText())
    }

    @Test fun `screen rendering and keyboard handlers preserve key values through target entry points`() {
        val source = fixture()
        val api = temp.resolve("screen-api")
        put(api, "net/minecraft/client/gui/Font.java", "package net.minecraft.client.gui; public class Font {}")
        put(api, "net/minecraft/client/gui/GuiGraphics.java", """
            package net.minecraft.client.gui;
            public class GuiGraphics { public void drawCenteredString(Font font, String text, int x, int y, int color) {} }
        """.trimIndent())
        put(api, "net/minecraft/client/KeyMapping.java", "package net.minecraft.client; public class KeyMapping { public boolean matches(int key, int scan) { return false; } }")
        put(api, "net/minecraft/client/gui/screens/Screen.java", """
            package net.minecraft.client.gui.screens;
            public class Screen {
                protected net.minecraft.client.gui.Font font;
                public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float partial) {}
                public boolean keyPressed(int key, int scan, int modifiers) { return false; }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Options.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.KeyMapping;
            class Options extends Screen {
                KeyMapping keys;
                public void render(GuiGraphics graphics, int x, int y, float partial) {
                    graphics.drawCenteredString(font, "preserved", x, y, 16777215);
                    super.render(graphics, x, y, partial);
                }
                public boolean keyPressed(int key, int scan, int modifiers) {
                    return keys.matches(key, scan) || super.keyPressed(key, scan, modifiers);
                }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        assertTrue(text.contains("void extractRenderState(GuiGraphicsExtractor graphics"), text)
        assertTrue(text.contains("graphics.centeredText(font, \"preserved\", x, y, 16777215)"), text)
        assertTrue(text.contains("super.extractRenderState(graphics, x, y, partial)"), text)
        assertTrue(text.contains("boolean keyPressed(net.minecraft.client.input.KeyEvent modporterKeyEvent)"), text)
        assertTrue(text.contains("int key = modporterKeyEvent.key();"), text)
        assertTrue(text.contains("keys.matches(new net.minecraft.client.input.KeyEvent(key, scan, 0))"), text)
        assertTrue(text.contains("super.keyPressed(new net.minecraft.client.input.KeyEvent(key, scan, modifiers))"), text)
    }

    private fun itemApi(): Path = temp.resolve("item-api").also { api ->
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public final boolean isClientSide = false; }")
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity { public net.minecraft.world.item.ItemStack getItemInHand(net.minecraft.world.InteractionHand hand) { return new net.minecraft.world.item.ItemStack(); } }
        """.trimIndent())
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        put(api, "net/minecraft/world/InteractionResultHolder.java", """
            package net.minecraft.world;
            public class InteractionResultHolder<T> {
                public static <T> InteractionResultHolder<T> success(T value) { return new InteractionResultHolder<>(); }
                public static <T> InteractionResultHolder<T> fail(T value) { return new InteractionResultHolder<>(); }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/TooltipFlag.java", "package net.minecraft.world.item; public interface TooltipFlag {}")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public class Component { public static Component literal(String value) { return new Component(); } }")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item {
                public static class TooltipContext {}
                public net.minecraft.world.InteractionResultHolder<ItemStack> use(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) { return null; }
                public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {}
            }
        """.trimIndent())
    }

    @Test fun `typed tag contains evaluates its receiver and key once and preserves numeric sentinel matching`() {
        val source = fixture()
        val api = temp.resolve("nbt-api")
        put(api, "net/minecraft/nbt/CompoundTag.java", """
            package net.minecraft.nbt;
            public class CompoundTag { public boolean contains(String name, int type) { return false; } }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Checks.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            class Checks {
                static CompoundTag tag() { return new CompoundTag(); }
                static String key() { return "value"; }
                boolean test() { return tag().contains(key(), 99); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyNbt.contains(tag(), key(), 99)"), file.readText())
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyNbt.java").exists())
    }

    @Test fun `variadic client packet sending moves to the client distributor without changing payload order`() {
        val source = fixture()
        val api = temp.resolve("network-api")
        put(api, "net/minecraft/network/protocol/common/custom/CustomPacketPayload.java", "package net.minecraft.network.protocol.common.custom; public interface CustomPacketPayload {}")
        put(api, "net/neoforged/neoforge/network/PacketDistributor.java", """
            package net.neoforged.neoforge.network;
            public class PacketDistributor {
                public static void sendToServer(net.minecraft.network.protocol.common.custom.CustomPacketPayload first, net.minecraft.network.protocol.common.custom.CustomPacketPayload... rest) {}
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Network.java", """
            package example;
            import net.neoforged.neoforge.network.PacketDistributor;
            import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
            class Network {
                void send(CustomPacketPayload first, CustomPacketPayload second) {
                    PacketDistributor.sendToServer(first);
                    PacketDistributor.sendToServer(first, second);
                }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(first);"))
        assertTrue(file.readText().contains("net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(first, second);"))
    }
}
