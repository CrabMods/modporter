package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeLegacyLootCodecAbiBoundaryTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `holds unresolved codec and list cohort while converting unrelated list`() {
        for ((visibility, sameNest) in listOf("public " to false, "protected " to false, "" to false,
            "private " to true, "private " to false)) {
            val project = Files.createTempDirectory(root, "cohort")
            val source = project.resolve("src/main/java/fixture")
            Files.createDirectories(source)
            val modifier = source.resolve("Append.java")
            val registration = source.resolve("Registration.java")
            val independent = source.resolve("Independent.java")
            val original = """
                package fixture;
                import com.google.gson.JsonObject;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.util.GsonHelper;
                import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
                import net.minecraft.world.level.storage.loot.LootContext;
                import net.minecraft.world.item.ItemStack;
                import net.minecraftforge.common.loot.GlobalLootModifierSerializer;
                import net.minecraftforge.common.loot.LootModifier;
                import java.util.List;
                public final class Append extends LootModifier {
                    private final ResourceLocation table;
                    private Append(LootItemCondition[] conditions, ResourceLocation table) {
                        super(conditions);
                        this.table = table;
                    }
                    @Override protected List<ItemStack> doApply(List<ItemStack> list, LootContext ctx) { return list; }
                    ${visibility}static final class Serializer extends GlobalLootModifierSerializer<Append> {
                        @Override public Append read(ResourceLocation name, JsonObject obj, LootItemCondition[] conditions) {
                            return new Append(conditions, new ResourceLocation(GsonHelper.getAsString(obj, "table")));
                        }
                        @Override public JsonObject write(Append instance) {
                            JsonObject obj = this.makeConditions(instance.conditions);
                            obj.addProperty("table", instance.table.toString());
                            return obj;
                        }
                    }
                }
            """.trimIndent()
            // Both a valid private same-nest registration (not yet proved by the migration)
            // and a merely parseable, illegal cross-nest reference must stay untouched.
            val registrationText = """
                package fixture;
                import net.minecraftforge.eventbus.api.SubscribeEvent;
                import net.minecraftforge.event.RegistryEvent;
                import net.minecraftforge.common.loot.GlobalLootModifierSerializer;
                public final class Registration {
                    @SubscribeEvent public static void enroll(RegistryEvent.Register<GlobalLootModifierSerializer<?>> event) {
                        event.getRegistry().register(new Append.Serializer().setRegistryName("fixture", "append"));
                    }
                }
            """.trimIndent()
            val originalSource = if (sameNest) original
                .replace("import java.util.List;", "import java.util.List;\n" +
                    "import net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.event.RegistryEvent;")
                .let { it.dropLast(1) + registrationText.substringAfter("public final class Registration {")
                    .replace("new Append.Serializer()", "new Serializer()") } else original
            Files.writeString(modifier, originalSource)
            if (!sameNest) Files.writeString(registration, registrationText)
            val independentText = """
                package fixture;
                import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
                import net.minecraft.world.level.storage.loot.LootContext;
                import net.minecraft.world.item.ItemStack;
                import net.minecraftforge.common.loot.LootModifier;
                import java.util.List;
                abstract class Independent extends LootModifier {
                    Independent(LootItemCondition[] conditions) { super(conditions); }
                    @Override protected List<ItemStack> doApply(List<ItemStack> list, LootContext ctx) { return list; }
                }
            """.trimIndent()
            Files.writeString(independent, independentText)
            val codecDry = ForgeLegacyLootCodecs().analyze(project)
            val listDry = ForgeLootListAbi().analyze(project)
            assertEquals(0, codecDry.changes.size)
            assertEquals(1, listDry.changes.size)
            assertEquals(independentText, Files.readString(independent))
            val codec = ForgeLegacyLootCodecs().apply(project)
            val list = ForgeLootListAbi().apply(project)
            assertEquals(codecDry.skipped, codec.skipped)
            assertEquals(listDry.skipped, list.skipped)
            assertEquals(0, codec.changes.size)
            assertEquals(1, list.changes.size)
            assertEquals(1, codec.skipped.size)
            assertEquals(1, list.skipped.size)
            assertEquals(originalSource, Files.readString(modifier))
            if (Files.exists(registration)) assertEquals(registrationText, Files.readString(registration))
            assertTrue(Files.readString(independent).contains("modporterNativeLoot"))
        }
    }
}
