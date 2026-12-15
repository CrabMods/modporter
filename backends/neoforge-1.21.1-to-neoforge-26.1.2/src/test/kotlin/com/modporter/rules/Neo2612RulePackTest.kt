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
    private fun fixture(name: String = "input"): Path = temp.resolve(name).createDirectories().also { root ->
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

    @Test fun `templated mod identity needs matching processed metadata from the selected loader`() {
        val root = temp.resolve("build-owner")
        put(root, "settings.gradle.kts", "rootProject.name = \"not-the-mod\"\ninclude(\"loader\")")
        val module = root.resolve("loader")
        val template = "[[mods]]\nmodId = \"\${MOD_ID}\"\n[[dependencies.\${MOD_ID}]]\nmodId = \"minecraft\""
        val file = put(module, "src/main/resources/META-INF/neoforge.mods.toml", template)
        fun proof(path: Path, output: String) {
            put(root, ".modporter/source-sdk/processed-mod.json", buildJsonObject {
                put("module", path.toString())
                put("template", template)
                put("result", output)
            }.toString())
        }
        val resolved = template.replace("\${MOD_ID}", "realmod")
        assertNull(Neo2612ModMetadata.modIdOrNull(module))
        proof(root.resolve("other"), resolved)
        assertNull(Neo2612ModMetadata.modIdOrNull(module))
        proof(module, template)
        assertNull(Neo2612ModMetadata.modIdOrNull(module))
        proof(module, resolved + "\n[[mods]]\nmodId=\"second\"")
        assertNull(Neo2612ModMetadata.modIdOrNull(module))
        proof(module, resolved)
        assertEquals("realmod", Neo2612ModMetadata.modIdOrNull(module))
        file.writeText(template.replace("MOD_ID", "ANOTHER"))
        assertNull(Neo2612ModMetadata.modIdOrNull(module))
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

    @Test fun `a script the build applies takes the target Java level too, a reference copy among sources does not`() {
        // Create: build.gradle applies gradle/java.gradle, which sets the toolchain and the compile release for the project.
        val source = fixture()
        put(source, "build.gradle", source.resolve("build.gradle").readText() + "\napply(from: \"./gradle/java.gradle\")\n")
        val applied = put(source, "gradle/java.gradle", """
            apply plugin: 'java'
            java.toolchain.languageVersion = JavaLanguageVersion.of(21)
            tasks.withType(JavaCompile).configureEach {
                it.options.encoding = 'UTF-8'
                it.options.release = 21
            }
        """.trimIndent())
        val reference = put(source, "src/references/old/build.gradle", "java.toolchain.languageVersion = JavaLanguageVersion.of(21)\n")
        val result = Neo2612BuildPass(context()).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = applied.readText()
        assertTrue(text.contains("java.toolchain.languageVersion = JavaLanguageVersion.of(25)"), text)
        assertTrue(text.contains("    it.options.release = 25"), text)
        assertFalse(text.contains("21"), text)
        assertEquals("java.toolchain.languageVersion = JavaLanguageVersion.of(21)\n", reference.readText())
    }

    @Test fun `broken source aborts the versioned engine before any writes`() {
        val source = fixture()
        put(source, "src/main/java/example/Example.java", "class Example { void broken( }")
        val before = source.resolve("build.gradle").readText()
        val result = MigrationEngine.run(source, context(), PipelineOptions(offline = true))
        assertTrue(result.totalErrors > 0)
        // Only the syntax gate ran; the final target compile gate records that it did not run.
        assertEquals(2, result.passResults.size)
        assertEquals("NeoForge 26.1.2 target compile gate", result.passResults.last().passName)
        assertEquals("compile gate not run: ${result.passResults.first().errors.size} gates", result.passResults.last().notes.single().text)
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
        assertEquals("example:item/wand", legacyItemModelChild(definition, "example:wand").getValue("model").jsonPrimitive.content)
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

    @Test fun `a registered item's food builder is rewritten inside its identified properties`() {
        val source = fixture()
        val api = temp.resolve("source-api")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item { public Item(Properties p) {} public static class Properties { public Properties food(net.minecraft.world.food.FoodProperties food) { return this; } } }
        """.trimIndent())
        put(api, "net/minecraft/world/effect/MobEffectInstance.java", "package net.minecraft.world.effect; public class MobEffectInstance { public MobEffectInstance(int duration) {} }")
        put(api, "net/minecraft/world/food/FoodProperties.java", """
            package net.minecraft.world.food;
            public class FoodProperties { public static class Builder {
                public Builder nutrition(int value) { return this; }
                public Builder effect(java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance> effect, float probability) { return this; }
                public FoodProperties build() { return null; } } }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            import java.util.function.Supplier;
            public class DeferredRegister<T> { public <I extends T> I register(String id, Supplier<? extends I> factory) { return factory.get(); } }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Items.java", """
            package example;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Items {
                static DeferredRegister<Item> ITEMS;
                // The golden snack.
                static Item SNACK = ITEMS.register("snack", () -> new Item(new Item.Properties().food((new FoodProperties.Builder()).nutrition(6).effect(() -> new MobEffectInstance(400), 1.0F).build())));
            }
        """.trimIndent())
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        // The registration wrapper's lambda parameter keeps the source's spacing after the comma (two blanks); compare tokens.
        assertTrue("    // The golden snack.\n    static Item SNACK = ITEMS.register(" in text, text)
        assertTrue(text.replace(Regex("\\s+"), " ").contains("static Item SNACK = ITEMS.register(\"snack\", modporterRegistrationId -> new Item(new Item.Properties().food((new FoodProperties.Builder()).nutrition(6).build(), " +
            "net.minecraft.world.item.component.Consumables.defaultFood().onConsume(new net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect(new MobEffectInstance(400), 1.0F)).build())" +
            ".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, modporterRegistrationId))));"), text)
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
                static ResourceLocation loc(String name) { return ResourceLocation.fromNamespaceAndPath(MODID, name.toLowerCase(java.util.Locale.ROOT)); }
                static void setup(Item item) { ItemProperties.register(item, loc("State"), (stack, world, entity, seed) -> 1.0F); }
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
        val model = legacyItemModelChild(Json.parseToJsonElement(source.resolve("src/main/resources/assets/example/items/wand.json").readText()), "example:wand")
        assertEquals("example:modporter_legacy_overrides", model.getValue("type").jsonPrimitive.content)
        val predicate = model.getValue("overrides").jsonArray.single().jsonObject.getValue("predicates").jsonArray.single().jsonObject
        assertEquals("example:state", predicate.getValue("id").jsonPrimitive.content)
        assertEquals(1.0F, predicate.getValue("threshold").jsonPrimitive.float)
    }

    @Test fun `vanilla-named properties on project items and constant identifiers keep the per-item callback`() {
        val source = fixture()
        val api = temp.resolve("owned-api")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return new ResourceLocation(); }
                public static ResourceLocation parse(String id) { return new ResourceLocation(); }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { public static class Properties {} public Item() {} public Item(Properties p) {} }")
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item FISHING_ROD = new Item(); }")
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
        put(api, "net/neoforged/bus/api/IEventBus.java", "package net.neoforged.bus.api; public interface IEventBus {}")
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", "package net.neoforged.neoforge.registries; public class DeferredHolder<T> implements java.util.function.Supplier<T> { public T get() { return null; } }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(String modid) { return new DeferredRegister<>(); }
                public void register(net.neoforged.bus.api.IEventBus bus) {}
                public <I extends T> DeferredHolder<I> register(String name, java.util.function.Supplier<I> factory) { return new DeferredHolder<>(); }
            }
        """.trimIndent())
        val items = put(source, "src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.*;
            class ModItems {
                // Untyped registry: the registration identity contract is another family's test.
                static final DeferredRegister<Object> ITEMS = DeferredRegister.create("example");
                static final DeferredHolder<Item> ROD = ITEMS.register("rod", Item::new);
                static final DeferredRegister<Item> TABBED = DeferredRegister.create("example");
                static void init(net.neoforged.bus.api.IEventBus bus) { TABBED.register(bus); }
                static final java.util.List<java.util.function.Supplier<Item>> visible = new java.util.ArrayList<>();
                static java.util.function.Supplier<Item> registerEntry(String name, java.util.function.Supplier<Item> make) {
                    java.util.function.Supplier<Item> held = TABBED.register(name, make);
                    visible.add(held);
                    return held;
                }
                static final java.util.function.Supplier<Item> PAN = registerEntry("pan", () -> new Item(new Item.Properties()));
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Visuals.java", """
            package example;
            import net.minecraft.client.renderer.item.ItemProperties;
            import net.minecraft.resources.ResourceLocation;
            class Visuals {
                private static final ResourceLocation STATE = ResourceLocation.fromNamespaceAndPath("example", "state");
                static void setup() {
                    ItemProperties.register(ModItems.ROD.get(), ResourceLocation.parse("cast"), (stack, world, entity, seed) -> 1.0F);
                    ItemProperties.register(ModItems.PAN.get(), ResourceLocation.parse("cooking"), (stack, world, entity, seed) -> 1.0F);
                    ItemProperties.register(ModItems.ROD.get(), STATE, (stack, world, entity, seed) -> 0.5F);
                }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            return Neo2612ApiTypesPass(context(), { config }, { solver }, Neo2612ItemVisuals()).apply(source)
        }
        val vanillaItem = file.readText().replace("ModItems.ROD.get(), ResourceLocation.parse(\"cast\")", "net.minecraft.world.item.Items.FISHING_ROD, ResourceLocation.parse(\"cast\")")
        val owned = file.readText()
        file.writeText(vanillaItem)
        val refused = run()
        assertTrue(refused.errors.any { "Cross-mod or vanilla property replacement" in it }, refused.errors.joinToString())
        assertEquals(vanillaItem, file.readText())
        file.writeText(owned)
        val originalItems = items.readText()
        items.writeText(originalItems.replace("return held;", "held = () -> net.minecraft.world.item.Items.FISHING_ROD; return held;"))
        assertTrue(run().errors.any { "Cross-mod or vanilla property replacement" in it })
        items.writeText(originalItems)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(3, Regex("LegacyItemVisuals.registerProperty").findAll(file.readText()).count(), file.readText())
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
        // The success is returned on the logical server (else branch of the level's client flag): 26.1.2 SUCCESS_SERVER.
        assertTrue(text.contains("net.minecraft.world.InteractionResult.SUCCESS_SERVER.heldItemTransformedTo(stack)"), text)
        assertTrue(text.contains("net.minecraft.world.item.component.TooltipDisplay modporterTooltipDisplay"), text)
        assertTrue(text.contains("java.util.function.Consumer<net.minecraft.network.chat.Component> lines"), text)
        assertTrue(text.contains("lines.accept(Component.literal(\"preserved\"))"), text)
        assertFalse(text.contains("import net.minecraft.world.InteractionResultHolder;"))
    }

    @Test fun `a non-success holder records its object for the game mode's hand read of the same use`() {
        val api = itemApi()
        val helper = "com.modporter.generated.example.v2612.world.LegacyItemUseResults"
        val registration = "$helper.converted(java.lang.invoke.MethodHandles.lookup().lookupClass());"
        class Run(val result: com.modporter.core.pipeline.PassResult, val source: Path, val text: String, val other: String?)
        var runs = 0
        fun run(body: String, extra: String? = null): Run {
            val source = fixture("holder-${++runs}")
            val file = put(source, "src/main/java/example/Flask.java", """
                package example;
                import net.minecraft.world.item.*;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.entity.player.Player;
                import net.minecraft.world.InteractionHand;
                import net.minecraft.world.InteractionResultHolder;
                class Flask extends Item {
                    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                        $body
                    }
                }
            """.trimIndent())
            val otherFile = extra?.let { put(source, "src/main/java/example/Other.java", it) }
            val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
            return Run(result, source, file.readText(), otherFile?.readText())
        }
        val generated = "src/main/java/com/modporter/generated/example/v2612"
        fun table(run: Run, name: String) = Regex("""Set<String> $name = Set\.of\(([^)]*)\);""")
            .find(run.source.resolve("$generated/world/LegacyItemUseResults.java").readText())?.groupValues?.get(1)
        // Any object, the hand read or another stack, is recorded as the return's last step; the named class enters the
        // port's table (no source edit).
        val accepted = run("""
            ItemStack stack = player.getItemInHand(hand);
            hand = InteractionHand.MAIN_HAND;
            if (level.isClientSide) return InteractionResultHolder.fail(player.getItemInHand(hand));
            return InteractionResultHolder.pass(new ItemStack());
        """)
        assertTrue(accepted.result.errors.isEmpty(), accepted.result.errors.joinToString())
        assertTrue(accepted.text.contains("return $helper.held(net.minecraft.world.InteractionResult.FAIL, player.getItemInHand(hand));"), accepted.text)
        assertTrue(accepted.text.contains("return $helper.held(net.minecraft.world.InteractionResult.PASS, new ItemStack());"), accepted.text)
        assertFalse(accepted.text.contains(registration), accepted.text)
        assertEquals("\"example.Flask\"", table(accepted, "CONVERTED"))
        assertEquals("", table(accepted, "PORTED"))
        val server = accepted.source.resolve("$generated/mixin/LegacyItemUseServerMixin.java").readText()
        assertTrue(server.contains("$helper.Frame frame = $helper.open();") && server.contains("package com.modporter.generated.example.v2612.mixin;"), server)
        assertTrue(accepted.source.resolve("$generated/mixin/LegacyItemUseClientMixin.java").readText().contains("lambda\$useItem\$0("))
        // Item#use returns the 26.1.2 result: the record of an earlier nested use is cleared.
        val plain = run("return super.use(level, player, hand);")
        assertTrue(plain.result.errors.isEmpty(), plain.result.errors.joinToString())
        assertTrue(plain.text.contains("return $helper.cleared(super.use(level, player, hand));") && !plain.text.contains(registration), plain.text)
        assertEquals("\"example.Flask\"", table(plain, "CONVERTED"))
        // A computed result: a Success carries the object as its transformed stack, any other result records it.
        val computed = run("""
            net.minecraft.world.InteractionResult result = level.isClientSide ? net.minecraft.world.InteractionResult.PASS : net.minecraft.world.InteractionResult.FAIL;
            return new InteractionResultHolder<>(result, player.getItemInHand(hand));
        """)
        assertTrue(computed.result.errors.isEmpty(), computed.result.errors.joinToString())
        assertTrue(computed.text.contains("return $helper.holder(result, player.getItemInHand(hand));"), computed.text)
        assertFalse(computed.text.contains("import net.minecraft.world.InteractionResultHolder;"), computed.text)
        assertEquals("\"example.Flask\"", table(computed, "CONVERTED"))
        val saved = run("""
            InteractionResultHolder<ItemStack> failure = new InteractionResultHolder<>(net.minecraft.world.InteractionResult.FAIL, player.getItemInHand(hand));
            if (level.isClientSide) return failure;
            hand = InteractionHand.MAIN_HAND;
            return failure;
        """)
        assertTrue(saved.result.errors.isEmpty(), saved.result.errors.joinToString())
        assertTrue(saved.text.contains("$helper.Holder failure = new $helper.Holder(net.minecraft.world.InteractionResult.FAIL, player.getItemInHand(hand));"), saved.text)
        assertEquals(2, Regex(Regex.escape("return $helper.held(failure.getResult(), failure.getObject());")).findAll(saved.text).count(), saved.text)
        assertEquals(1, Regex(Regex.escape("player.getItemInHand(hand)")).findAll(saved.text).count(), saved.text)
        assertFalse(saved.text.contains("import net.minecraft.world.InteractionResultHolder;"), saved.text)
        assertEquals("\"example.Flask\"", table(saved, "CONVERTED"))
        val reassigned = run("""
            InteractionResultHolder<ItemStack> failure = new InteractionResultHolder<>(net.minecraft.world.InteractionResult.FAIL, player.getItemInHand(hand));
            failure = InteractionResultHolder.fail(new ItemStack());
            return failure;
        """)
        assertTrue(reassigned.result.errors.any { "Indirect interaction holder return" in it }, reassigned.result.errors.joinToString())
        assertFalse(reassigned.text.contains("$helper.held("), reassigned.text)
        // A converted superclass use returned as is keeps its own record; a success-only use needs no registration. Named
        // classes below a converted one are in the table; an anonymous class registers itself from a static initializer,
        // also when it is created in a lambda (a registry supplier).
        val chained = run("return InteractionResultHolder.fail(player.getItemInHand(hand));", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResultHolder;
            class Other extends Flask {
                static final java.util.function.Supplier<Item> SPARE = () -> new Item() {
                    @Override public InteractionResultHolder<ItemStack> use(Level inner, Player user, InteractionHand used) {
                        return InteractionResultHolder.pass(user.getItemInHand(used));
                    }
                };
                static final Item PLAIN = new Flask() {};
                static class Inner extends Flask {}
                static class Below extends Other {}
                static class Elsewhere extends Item {}
                public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    return level.isClientSide ? super.use(level, player, hand) : InteractionResultHolder.success(new ItemStack());
                }
            }
        """.trimIndent())
        assertTrue(chained.result.errors.isEmpty(), chained.result.errors.joinToString())
        val other = requireNotNull(chained.other)
        assertTrue(other.contains("? super.use(level, player, hand) :") && !other.contains("cleared("), other)
        assertEquals(1, Regex(Regex.escape("$helper.converted(")).findAll(other).count(), other)
        assertEquals(1, Regex(Regex.escape("$helper.ported(")).findAll(other).count(), other)
        assertTrue(Regex("""new Flask\(\) \{\s*static \{\s*${Regex.escape("$helper.ported(")}""").containsMatchIn(other), other)
        assertTrue(other.contains("return $helper.held(net.minecraft.world.InteractionResult.PASS, user.getItemInHand(used));"), other)
        assertEquals("\"example.Flask\", \"example.Other\"", table(chained, "CONVERTED"))
        assertEquals("\"example.Other\$Below\", \"example.Other\$Inner\"", table(chained, "PORTED"))
        val successOnly = run("return InteractionResultHolder.success(player.getItemInHand(hand));")
        assertTrue(successOnly.result.errors.isEmpty(), successOnly.result.errors.joinToString())
        assertFalse(successOnly.text.contains("converted("), successOnly.text)
        assertFalse(successOnly.source.resolve("$generated/world/LegacyItemUseResults.java").exists())
        // A finally block would run after the record, before the game mode reads it.
        val finallyBlock = run("try { return InteractionResultHolder.fail(player.getItemInHand(hand)); } finally { player.getItemInHand(hand); }")
        assertTrue(finallyBlock.result.errors.any { "returns inside a try with a finally block or resources" in it }, finallyBlock.result.errors.joinToString())
        assertFalse(finallyBlock.text.contains("held("))
        // A project override returning super.use from a try with a finally block runs code after the superclass use recorded.
        val overridden = run("return InteractionResultHolder.fail(player.getItemInHand(hand));", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResultHolder;
            class Other extends Flask {
                public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    try { return super.use(level, player, hand); } finally { player.getItemInHand(hand); }
                }
            }
        """.trimIndent())
        assertTrue(overridden.result.errors.any { "returns inside a try with a finally block or resources" in it }, overridden.result.errors.joinToString())
    }

    @Test fun `an explicit equipment swap keeps the legacy full stack and non-success hand result`() {
        val api = itemApi()
        val item = api.resolve("net/minecraft/world/item/Item.java")
        item.writeText(item.readText().replace("public class Item {", """
            public class Item {
                public static class Properties {}
                public Item(Properties properties) {}
        """.trimIndent()))
        put(api, "net/minecraft/world/entity/EquipmentSlot.java",
            "package net.minecraft.world.entity; public enum EquipmentSlot { HEAD, MAINHAND }")
        put(api, "net/minecraft/world/item/Equipable.java", """
            package net.minecraft.world.item;
            import net.minecraft.world.*;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            public interface Equipable {
                EquipmentSlot getEquipmentSlot();
                default InteractionResultHolder<ItemStack> swapWithEquipmentSlot(Item item, Level level, Player player, InteractionHand hand) { return null; }
            }
        """)
        val project = fixture("explicit-equipment-swap")
        val source = put(project, "src/main/java/example/Goggles.java", """
            package example;
            import net.minecraft.world.*;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            public class Goggles extends Item implements Equipable {
                public Goggles(Properties properties) { super(properties); }
                @Override public EquipmentSlot getEquipmentSlot() { return EquipmentSlot.HEAD; }
                @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
                    return swapWithEquipmentSlot(this, level, player, hand);
                }
            }
        """)
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(project.resolve("src/main/java")), ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = source.readText()
        assertTrue("LegacyEquipmentSwap.swap(this, level, player, hand)" in output, output)
        assertTrue("LegacyItemInterfaces.equipable(properties" in output, output)
        val generated = project.resolve("src/main/java/com/modporter/generated/example/v2612/world/LegacyEquipmentSwap.java").readText()
        assertTrue("!ItemStack.matches(inHand, equipped)" in generated, generated)
        assertTrue("inHand.copyAndClear()" in generated, generated)
        assertTrue("Stats.ITEM_USED.get(item)" in generated, generated)
        assertTrue("LegacyItemUseResults.held(InteractionResult.FAIL, inHand)" in generated, generated)
    }

    @Test fun `project code reading an item use holder reads the 1_21_1 holder through the game modes' frame`() {
        val api = itemApi()
        val helper = "com.modporter.generated.example.v2612.world.LegacyItemUseResults"
        var runs = 0
        fun run(body: String): Pair<com.modporter.core.pipeline.PassResult, String> {
            val source = fixture("consumer-${++runs}")
            val file = put(source, "src/main/java/example/Deployer.java", """
                package example;
                import net.minecraft.world.item.*;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.entity.player.Player;
                import net.minecraft.world.InteractionHand;
                import net.minecraft.world.InteractionResultHolder;
                class Deployer {
                    static void consume(InteractionResultHolder<ItemStack> holder) {}
                    static void act(Item item, ItemStack stack, Level level, Player player, InteractionHand hand) {
                        $body
                    }
                }
            """.trimIndent())
            val solver = CombinedTypeSolver(JavaParserTypeSolver(api), JavaParserTypeSolver(source.resolve("src/main/java")), ReflectionTypeSolver())
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
            if (result.errors.isEmpty()) assertTrue(source.resolve("src/main/java/${helper.replace('.', '/')}.java").exists())
            return result to file.readText()
        }
        // Create's DeployerHandler: a local holder read through getResult()/getObject(), and a direct getObject().
        val (accepted, text) = run("""
            InteractionResultHolder<ItemStack> held = item.use(level, player, hand);
            if (held.getResult().consumesAction()) return;
            ItemStack object = held.getObject();
            ItemStack direct = stack.use(level, player, hand).getObject();
            item.use(level, player, hand);
        """)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(text.contains("$helper.Holder held = $helper.use(item, level, player, hand);"), text)
        assertTrue(text.contains("held.getResult().consumesAction()") && text.contains("ItemStack object = held.getObject();"), text)
        assertTrue(text.contains("ItemStack direct = $helper.use(stack, level, player, hand).getObject();"), text)
        assertTrue(Regex("""(?m)^\s*item\.use\(level, player, hand\);$""").containsMatchIn(text), text)
        // The holder parameter of `consume` keeps the import: only the transported variable's type was replaced.
        assertTrue(text.contains("import net.minecraft.world.InteractionResultHolder;"), text)
        assertEquals(2, accepted.notes.count { Regex("""Deployer(\.java)?:\d+ reads the holder of an item use""").containsMatchIn(it.text) }, accepted.notes.joinToString())
        // Any other reading of the holder fails closed.
        val passed = run("consume(item.use(level, player, hand));").first
        assertTrue(passed.errors.any { "Item use holder is read other than through getResult()/getObject()" in it }, passed.errors.joinToString())
        val escaped = run("InteractionResultHolder<ItemStack> held = item.use(level, player, hand); consume(held);").first
        assertTrue(escaped.errors.any { "Item use holder variable is read other than through getResult()/getObject()" in it }, escaped.errors.joinToString())
        val reassigned = run("InteractionResultHolder<ItemStack> held = item.use(level, player, hand); held = stack.use(level, player, hand); held.getObject();").first
        assertTrue(reassigned.errors.any { "Item use holder" in it }, reassigned.errors.joinToString())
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
        // 1.21.1 Font.adjustColor drew an alpha-less color opaque; 26.1.2 skips alpha zero.
        assertTrue(text.contains("graphics.centeredText(font, \"preserved\", x, y, 0xFFFFFFFF)"), text)
        assertTrue(text.contains("super.extractRenderState(graphics, x, y, partial)"), text)
        assertTrue(text.contains("boolean keyPressed(net.minecraft.client.input.KeyEvent modporterKeyEvent)"), text)
        assertTrue(text.contains("int key = modporterKeyEvent.key();"), text)
        assertTrue(text.contains("keys.matches(new net.minecraft.client.input.KeyEvent(key, scan, 0))"), text)
        assertTrue(text.contains("super.keyPressed(new net.minecraft.client.input.KeyEvent(key, scan, modifiers))"), text)
    }

    private fun itemApi(): Path = temp.resolve("item-api").also { api ->
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public net.minecraft.world.InteractionResultHolder<ItemStack> use(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/InteractionResult.java", "package net.minecraft.world; public enum InteractionResult { SUCCESS, CONSUME, PASS, FAIL; public boolean consumesAction() { return false; } }")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }")
        // As in 1.21.1, Level is a LevelReader: the interaction side analysis binds the use method's level parameter.
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level implements LevelReader { public final boolean isClientSide = false; }")
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity { public net.minecraft.world.item.ItemStack getItemInHand(net.minecraft.world.InteractionHand hand) { return new net.minecraft.world.item.ItemStack(); } }
        """.trimIndent())
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        put(api, "net/minecraft/world/InteractionResultHolder.java", """
            package net.minecraft.world;
            public class InteractionResultHolder<T> {
                public InteractionResultHolder() {}
                public InteractionResultHolder(InteractionResult result, T value) {}
                public static <T> InteractionResultHolder<T> success(T value) { return new InteractionResultHolder<>(); }
                public static <T> InteractionResultHolder<T> fail(T value) { return new InteractionResultHolder<>(); }
                public static <T> InteractionResultHolder<T> pass(T value) { return new InteractionResultHolder<>(); }
                public InteractionResult getResult() { return null; }
                public T getObject() { return null; }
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
