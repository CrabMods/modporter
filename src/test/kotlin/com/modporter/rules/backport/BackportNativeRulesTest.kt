package com.modporter.rules.backport

import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportNativeRulesTest {
    @TempDir lateinit var root: Path
    private val next = PlatformCoordinate.parse("neoforge@26.1.2")
    private val middle = PlatformCoordinate.parse("neoforge@1.21.1")
    private val old = PlatformCoordinate.parse("forge@1.20.1")

    private fun fixture(name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(text)
    }

    @Test fun `compound child lowering preserves native CustomData calls and unrelated names`() {
        val before = """
            package demo;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            class Example {
                CompoundTag copy(ItemStack item){
                    return item.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompoundOrEmpty("child");
                }
                CompoundTag child(ItemStack item){
                    CompoundTag root = item.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                    return root.contains("child") ? root.getCompoundOrEmpty("child") : null;
                }
                void update(ItemStack item){
                    CustomData.update(DataComponents.CUSTOM_DATA, item, root -> {
                        CompoundTag value = root.getCompoundOrEmpty("child");
                        if (value.isEmpty()) root.remove("child"); else root.put("child", value);
                    });
                }
                Object unrelated(KnownPeer other) { return other.getCompoundOrEmpty(7); }
            }
            final class KnownPeer { Object getCompoundOrEmpty(int index) {return this;} }
        """.trimIndent().replace("\n", "\r\n")
        val file = fixture("src/main/java/demo/Example.java", before)
        val unrelated = fixture("src/main/java/demo/Unrelated.java",
            "package demo; class Unrelated { Object read(Other other) { return other.getCompoundOrEmpty(1); } }")
        val unrelatedBefore = unrelated.readText()
        val pass = BackportIdentifierPass()
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(before, file.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(before.replace("getCompoundOrEmpty(\"child\")", "getCompound(\"child\")"), file.readText())
        assertTrue(pass.analyze(root).changes.isEmpty())
        assertEquals(unrelatedBefore, unrelated.readText())
    }

    @Test fun `compound child lowering does not trust arbitrary native-typed virtual receivers or callbacks`() {
        val write = fixture("src/main/java/demo/Closed.java", """
            package demo;
            import net.minecraft.resources.Identifier;
            class Closed { Identifier id; }
        """.trimIndent())
        val invalid = fixture("src/main/java/demo/Open.java", """
            package demo;
            import net.minecraft.nbt.CompoundTag;
            class Open { CompoundTag child(CompoundTag root){return root.getCompoundOrEmpty("child");} }
        """.trimIndent())
        val writeBefore = write.readText()
        val invalidBefore = invalid.readText()
        val result = BackportIdentifierPass().apply(root)
        assertTrue(result.errors.any { "not a proven native CompoundTag" in it }, result.errors.joinToString())
        assertEquals(writeBefore, write.readText())
        assertEquals(invalidBefore, invalid.readText())

        invalid.writeText("""
            package demo;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            class Open {
                void read(ItemStack stack){
                    OtherCustomData.update(DataComponents.CUSTOM_DATA, stack, root -> root.getCompoundOrEmpty("child"));
                }
            }
        """.trimIndent())
        val callback = BackportIdentifierPass().apply(root)
        assertTrue(callback.errors.any { "callback is not native CustomData.update" in it }, callback.errors.joinToString())
        assertEquals(writeBefore, write.readText())

        invalid.writeText("""
            package demo;
            import net.minecraft.nbt.ListTag;
            class Open { Object child(ListTag root, int index){return root.getCompoundOrEmpty(index);} }
        """.trimIndent())
        val list = BackportIdentifierPass().apply(root)
        assertTrue(list.errors.any { "needs a separate typed-list rule" in it }, list.errors.joinToString())
        assertEquals(writeBefore, write.readText())

        invalid.writeText("""
            package demo;
            import net.minecraft.nbt.CompoundTag;
            class Open {
                CompoundTag child() {
                    CompoundTag root = new CompoundTag();
                    return root.getCompoundOrEmpty(7);
                }
            }
        """.trimIndent())
        val wrongKey = BackportIdentifierPass().apply(root)
        assertTrue(wrongKey.errors.any { "proven String argument" in it }, wrongKey.errors.joinToString())
        assertEquals(writeBefore, write.readText())
    }

    @Test fun `identifier pass preserves comments and strings and converts declared owners`() {
        val src = fixture("module/src/main/java/demo/Example.java", """
            package demo;
            import net.minecraft.resources.Identifier;
            import static net.minecraft.resources.Identifier.parse;
            // Identifier text is not a Java type use.
            class Example {
                static final String LABEL = "net.minecraft.resources.Identifier";
                net.minecraft.resources.Identifier direct = parse("test:test");
                Identifier nested = Identifier.fromNamespaceAndPath("test", "test");
            }
        """.trimIndent())
        val original = src.readText()
        val pass = BackportIdentifierPass()
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(original, src.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val after = src.readText()
        assertTrue("import net.minecraft.resources.ResourceLocation;" in after)
        assertTrue("import static net.minecraft.resources.ResourceLocation.parse;" in after)
        assertTrue("net.minecraft.resources.ResourceLocation direct" in after)
        assertTrue("ResourceLocation nested = ResourceLocation.fromNamespaceAndPath" in after)
        assertTrue("String LABEL = \"net.minecraft.resources.Identifier\"" in after)
        assertTrue("// Identifier text" in after)
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test fun `fails closed on ambiguous wildcard type and leaves other files unchanged`() {
        val valid = fixture("src/main/java/demo/Using.java", "import net.minecraft.resources.Identifier; class Using { Identifier field; }")
        val before = valid.readText()
        fixture("src/main/java/demo/Ambiguous.java", "import net.minecraft.resources.*; class Ambiguous { Identifier field; }")
        assertTrue(BackportIdentifierPass().apply(root).errors.any { "Wildcard" in it })
        assertEquals(before, valid.readText())
    }


    @Test fun `native criterion import and two explicit types compose without changing builder arguments`() {
        val source = "net.minecraft.advancements.criterion.ItemPredicate"
        val target = "net.minecraft.advancements.critereon.ItemPredicate"
        val before = """
            package demo;
            import net.minecraft.resources.Identifier;
            import ${source};
            class Example {
                Identifier id;
                ${source} item;
                void set(${source} next) {
                    item = ItemPredicate.Builder.item().of(lookup, id).build();
                }
                static final String LABEL = "${source}";
                // ${source}
            }
        """.trimIndent().replace("\n", "\r\n")
        val file = fixture("src/main/java/demo/Example.java", before)
        val pass = BackportIdentifierPass()
        assertTrue(pass.analyze(root).errors.isEmpty())
        assertEquals(before, file.readText())
        val after = pass.apply(root).changes.single().after
        assertEquals(3, target.toRegex(RegexOption.LITERAL).findAll(after).count())
        assertTrue("ResourceLocation id;" in after)
        assertTrue(".of(lookup, id)" in after)
        assertTrue("\"$source\"" in after && "// $source" in after)
        assertEquals(before.count { it == '\r' }, after.count { it == '\r' })
        assertEquals(after, file.readText())
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test fun `native criterion spellings refuse ambiguous ownership and static member assumptions`() {
        val source = "net.minecraft.advancements.criterion.ItemPredicate"
        val valid = fixture("src/main/java/demo/Valid.java", "package demo; import $source; class Valid { ItemPredicate x; }")
        val before = valid.readText()
        val path = "src/main/java/demo/Ambiguous.java"
        val variants = listOf(
            "import net.minecraft.advancements.criterion.*; class Uncertain { ItemPredicate f; }",
            "import $source; import other.ItemPredicate; class Uncertain { ItemPredicate f; }",
            "import $source; class Uncertain<ItemPredicate> { ItemPredicate f; }",
            "import static $source.Builder; class Uncertain {}",
            "class Uncertain { Object f = $source.Builder.item(); }",
            "class Uncertain { Object net; $source f; }",
            "class Uncertain { net.minecraft.advancements.criterion./* trivia */ItemPredicate f; }"
        )
        for (variant in variants) {
            fixture(path, variant)
            val plan = BackportIdentifierPass().apply(root)
            assertTrue(plan.errors.isNotEmpty(), variant)
            assertEquals(before, valid.readText())
            assertEquals(variant, root.resolve(path).readText())
        }
    }


    @Test fun `native ITEM lookup preserves parsing and handler order when composed with the identifier carrier`() {
        val file = fixture("src/main/java/demo/Lookup.java", """
            package demo;
            import net.minecraft.resources.Identifier;
            import net.minecraft.core.registries.BuiltInRegistries;
            class Lookup {
                Object item(String text) {
                    var value = BuiltInRegistries.ITEM.getValue(Identifier.parse(text));
                    if (value == null) return null;
                    return value;
                }
                Object block(String text) { return BuiltInRegistries.BLOCK.getValue(Identifier.parse(text)); }
            }
        """.trimIndent().replace("\n", "\r\n"))
        val before = file.readText()
        val pass = BackportIdentifierPass()
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(before, file.readText())
        val edit = plan.changes.single()
        assertEquals("backport-identifier", edit.ruleId)
        assertEquals(before.replace("ITEM.getValue", "ITEM.get").replace("Identifier", "ResourceLocation"), edit.after)
        val unknown = fixture("src/main/java/demo/Unknown.java", """
            package demo;
            import net.minecraft.core.registries.BuiltInRegistries;
            class Unknown { Object lookup(Object unknown) { return BuiltInRegistries.ITEM.getValue(unknown); } }
        """.trimIndent())
        assertTrue(pass.apply(root).errors.any { "identifier carrier" in it })
        assertEquals(before, file.readText())
        assertTrue("getValue(unknown)" in unknown.readText())
    }


    @Test fun `direction calls retain true native ownership nested vector order and source trivia`() {
        val source = """
            package demo;
            import net.minecraft.core.Direction;
            class Walk {
                Object a(Direction d) {
                    Direction step = d;
                    return move(Direction.UP.getUnitVec3i(), step.getOpposite().getUnitVec3i());
                }
                String title = "getUnitVec3i";
                // getUnitVec3i is a native member; don't edit prose.
            }
        """.trimIndent()
        val file = fixture("src/main/java/demo/Walk.java", source)
        val pass = BackportIdentifierPass()
        assertTrue(pass.analyze(root).errors.isEmpty())
        assertEquals(source, file.readText())
        val control = fixture("src/main/java/demo/Other.java",
            "import thirdparty.Direction; class Other { Object f(Direction d) { return d.getUnitVec3i(); } }")
        val accepted = pass.apply(root)
        assertEquals(1, accepted.changeCount)
        assertEquals(source.replace("getUnitVec3i()", "getNormal()"), file.readText())
        assertTrue("d.getUnitVec3i()" in control.readText())
        val before = file.readText()
        fixture("src/main/java/demo/Bad.java",
            "import net.minecraft.core.Direction; class Bad { Object f(Object x) { return x.getUnitVec3i(); } }")
        assertTrue(pass.apply(root).errors.any { "Direction receiver" in it })
        assertEquals(before, file.readText())
    }


    @Test fun `bound Screen callback restores the three native keys without rewriting anything else`() {
        val original = neutralScreen()
        val screen = fixture("src/main/java/demo/Panel.java", original)
        val controlText = """
            package other;
            import another.Panel;
            class Unrelated extends Panel {
                Object name(){return "keyPressed";}
                void test(){ class Panel { void keyPressed(String name) {} } new Panel().keyPressed("independent"); }
            }
        """.trimIndent()
        val other = fixture("src/main/java/other/Unrelated.java", controlText)
        val pass = BackportIdentifierPass()
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(original, screen.readText())
        val after = plan.changes.single().after
        assertTrue("keyPressed(int key, int scan, int mods)" in after)
        assertTrue("matches(key, scan)" in after)
        assertTrue("return super.keyPressed(key, scan, mods)" in after)
        assertEquals(original.substringAfter("    int existing()"), after.substringAfter("    int existing()"))
        assertEquals(original.substringBefore("    @Override"), after.substringBefore("    @Override"))
        assertEquals("backport-identifier", pass.apply(root).changes.single().ruleId)
        assertEquals(after, screen.readText())
        assertEquals(controlText, other.readText())
        assertTrue(pass.analyze(root).changes.isEmpty())
    }

    @Test fun `a downstream Screen override without super blocks the whole staged keyboard migration`() {
        val original = neutralScreen()
        val screen = fixture("src/main/java/demo/Panel.java", original)
        val otherPath = "src/main/java/other/Child.java"
        for ((type, body, finding) in listOf(
            Triple("Panel", "@Override public boolean keyPressed(net.minecraft.client.input.KeyEvent value) { return false; }",
                "still overrides native keyPressed(KeyEvent)"),
            Triple("demo.Panel", "", "needs resolved key callback inheritance")
        )) {
            val other = fixture(otherPath, "package other; import demo.Panel; class Child extends $type { $body }")
            val old = other.readText()
            val pass = BackportIdentifierPass()
            val outcome = pass.apply(root)
            assertTrue(outcome.errors.any { "src/main/java/demo/Panel.java" in it.replace('\\', '/') && finding in it },
                outcome.errors.toString())
            assertEquals(original, screen.readText())
            assertEquals(old, other.readText())
        }
    }

    private fun neutralScreen() = """
        package demo;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.screens.Screen;
        class Panel extends Screen {
            @Override
            public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
                int key = event.key();
                int scan = event.scancode();
                int mods = event.modifiers();
                if (Minecraft.getInstance().options.keyInventory.matches(new net.minecraft.client.input.KeyEvent(key, scan, 0))) {
                    this.onClose();
                    return true;
                } else {
                    return super.keyPressed(event);
                }
            }
            int existing() { return 867; }
        }
    """.trimIndent()

    @Test fun `native key lookups preserve both argument evaluations and do not touch event handlers`() {
        val original = """
            import com.mojang.blaze3d.platform.InputConstants;
            import net.minecraft.client.Minecraft;
            class Query {
                Object name() { return InputConstants.getKey(new net.minecraft.client.input.KeyEvent(code(), scancode(), 0)); }
                boolean down() { return InputConstants.isKeyDown(Minecraft.getInstance().getWindow(), code()); }
                boolean keyPressed(Object event) { return false; }
            }
        """.trimIndent()
        val file = fixture("src/main/java/demo/Query.java", original)
        val pass = BackportIdentifierPass()
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty())
        assertEquals(original, file.readText())
        assertEquals(original.replace("new net.minecraft.client.input.KeyEvent(code(), scancode(), 0)", "code(), scancode()")
            .replace("Minecraft.getInstance().getWindow(),", "Minecraft.getInstance().getWindow().getWindow(),"),
            plan.changes.single().after)
        val refused = fixture("src/main/java/demo/No.java",
            "import com.mojang.blaze3d.platform.InputConstants; class No { Object x = InputConstants.getKey(event()); }")
        assertTrue(pass.apply(root).errors.any { "ordinary KeyEvent bundle" in it })
        assertTrue("getKey(event())" in refused.readText())
        assertEquals(original, file.readText())
    }


    @Test fun `main player inventory list changes carrier but preserves all slot selection and null handling`() {
        val old = """
            import net.minecraft.world.entity.player.Player;
            class InventoryView {
                final Player sameOwner = null;
                Object main(Player p) {
                    if (p.getInventory().getNonEquipmentItems() == null) return null;
                    return p.getInventory().getNonEquipmentItems().subList(0, 9);
                }
                Object field() { return this.sameOwner.getInventory().getNonEquipmentItems(); }
            }
        """.trimIndent()
        val f = fixture("src/main/java/demo/InventoryView.java", old)
        val pass = BackportIdentifierPass()
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(old.replace("getNonEquipmentItems()", "items"), plan.changes.single().after)
        val ambiguous = fixture("src/main/java/demo/Unknown.java",
            "import net.minecraft.world.entity.player.Player; class Unknown { Object f(Object other) { return other.getInventory().getNonEquipmentItems(); } }")
        assertTrue(pass.apply(root).errors.any { "lexically bound vanilla Player" in it })
        assertEquals(old, f.readText())
        assertTrue("getNonEquipmentItems()" in ambiguous.readText())
    }


    @Test fun `ordinary CompoundTag empty string fallback composes without touching unrelated consumers`() {
        val before = """
            import net.minecraft.nbt.CompoundTag;
            class Read {
                String value;
                Read(CompoundTag tag, String key) {
                    value = tag.getStringOr(key, "").toUpperCase();
                }
            }
        """.trimIndent().replace("\n", "\r\n")
        val file = fixture("src/main/java/demo/Read.java", before)
        val pass = BackportIdentifierPass()
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(before.replace("getStringOr(key, \"\")", "getString(key)"), plan.changes.single().after)
        val refused = fixture("src/main/java/demo/Nonempty.java",
            "import net.minecraft.nbt.CompoundTag; class Nonempty { String read(CompoundTag tag) { return tag.getStringOr(\"key\", \"keep\"); } }")
        assertTrue(pass.apply(root).errors.any { "native empty default" in it })
        assertEquals(before, file.readText())
        assertTrue("getStringOr" in refused.readText())
    }

    @Test fun `recipe changes chain from compact form to Forge legacy and relocate the file`() {
        val relative = "src/generated/resources/data/demo/recipe/example.json"
        val source = fixture(relative, """{"type":"minecraft:crafting_shaped","pattern":["a"],"key":{"a":"#minecraft:planks"},"result":{"id":"demo:test","count":2}}""")
        val pre = source.readText()
        val first = BackportDataPass(next, middle)
        assertEquals(1, first.analyze(root).changes.size)
        assertEquals(pre, source.readText())
        assertTrue(first.apply(root).errors.isEmpty())
        val middleDoc = Json.parseToJsonElement(source.readText()).jsonObject
        assertEquals("minecraft:planks", middleDoc.getValue("key").jsonObject.getValue("a").jsonObject.getValue("tag").jsonPrimitive.content)
        val second = BackportDataPass(middle, old)
        assertTrue(second.apply(root).errors.isEmpty())
        assertFalse(source.exists())
        val legacyPath = root.resolve(relative.replace("/recipe/", "/recipes/"))
        val legacy = Json.parseToJsonElement(legacyPath.readText()).jsonObject
        assertEquals("demo:test", legacy.getValue("result").jsonObject.getValue("item").jsonPrimitive.content)
        assertEquals("2", legacy.getValue("result").jsonObject.getValue("count").jsonPrimitive.content)
    }

    @Test fun `known Forge recipe and recipe unlock tags map together without rewriting unknown tags`() {
        val dir = "src/generated/resources/data/demo"
        val recipe = fixture("$dir/recipe/example.json",
            """{"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:gems/diamond"}],"result":{"id":"demo:test"}}""")
        val advancement = fixture("$dir/advancement/recipes/example.json",
            """{"parent":"minecraft:recipes/root","criteria":{"has_item":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":"#c:gems/diamond"}]}}},"requirements":[["has_item"]],"rewards":{"recipes":["demo:example"]}}""")
        val unknown = fixture("$dir/recipe/unknown.json",
            """{"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:gems/unverified"}],"result":{"id":"demo:test"}}""")
        val pass = BackportDataPass(middle, old)
        val rejected = pass.apply(root)
        assertTrue(rejected.errors.any { "c:gems/unverified" in it })
        assertTrue(rejected.changes.isEmpty())
        assertTrue(recipe.exists())
        assertTrue(advancement.exists())
        java.nio.file.Files.delete(unknown)
        val accepted = pass.apply(root)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.toString())
        assertFalse(recipe.exists())
        assertFalse(advancement.exists())
        assertTrue("forge:gems/diamond" in root.resolve("$dir/recipes/example.json").readText())
        assertTrue("forge:gems/diamond" in root.resolve("$dir/advancements/recipes/example.json").readText())
    }

    @Test fun `resource collisions and unknown serializers block every edit`() {
        fixture("src/main/resources/data/demo/loot_table/only.json", "{}")
        fixture("src/main/resources/data/demo/loot_tables/only.json", "{}")
        fixture("src/main/resources/data/demo/recipe/custom.json", """{"type":"demo:custom"}""")
        val pack = fixture("src/main/resources/pack.mcmeta", """{"pack":{"pack_format":48,"description":"demo"}}""")
        val original = pack.readText()
        val result = BackportDataPass(middle, old).apply(root)
        assertTrue(result.errors.any { "collides" in it })
        assertTrue(result.errors.any { "No checked" in it })
        assertEquals(original, pack.readText())
    }

    @Test fun `Neo build pins map to checked Gradle and loader versions without editing other contracts`() {
        val build = fixture("build.gradle", """plugins {
            id("net.neoforged.moddev") version "2.0.148"
        }
        java.toolchain.languageVersion = JavaLanguageVersion.of(25)
        neoForge {
            runs {
                data {
                    clientData()
                }
            }
        }
        // JavaLanguageVersion.of(25)
        dependencies { compileOnly("example:dependency:26.1.2") }
        """.trimIndent())
        val props = fixture("gradle.properties", "minecraft_version=26.1.2\r\nneo_forge_version=26.1.2.126\r\n")
        val wrapper = fixture("gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n")
        val pass = BackportNeoBuildPass()
        assertEquals(3, pass.analyze(root).changes.size)
        assertTrue("2.0.148" in build.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("2.0.140" in build.readText())
        assertTrue("JavaLanguageVersion.of(21)" in build.readText())
        assertTrue("data()" in build.readText())
        assertTrue("// JavaLanguageVersion.of(25)" in build.readText())
        assertTrue("example:dependency:26.1.2" in build.readText())
        assertEquals("minecraft_version=1.21.1\r\nneo_forge_version=21.1.230\r\n", props.readText())
        assertTrue("gradle-8.14.4-bin.zip" in wrapper.readText())
        assertTrue("distributionSha256Sum=f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d" in wrapper.readText())
    }

    @Test fun `ambiguous literal version refuses all bootstrap edits`() {
        val properties = fixture("gradle.properties", "minecraft_version=26.1.2\nmc_version=26.1.2\nneo_forge_version=26.1.2.126\n")
        val original = properties.readText()
        val result = BackportNeoBuildPass().apply(root)
        assertTrue(result.errors.any { "unambiguous" in it })
        assertTrue(result.changes.isEmpty())
        assertEquals(original, properties.readText())
    }
}
