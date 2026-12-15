package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OrdinaryCallbackOutputTest {
    private val event = """
        package sky;
        import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;

        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "sky", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class LanternSource {
            private static int seen;

            @SubscribeEvent(receiveCanceled = true)
            public static void collect(GatherDataEvent event) {
                if (event.includeClient()) seen++;
            }
        }
    """.trimIndent()

    private val armor = """
        package sky;
        import java.util.function.Consumer;
        import net.minecraft.client.model.HumanoidModel;
        import net.minecraft.world.entity.EquipmentSlot;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;
        import net.minecraftforge.client.IItemRenderProperties;

        final class LinenHood extends Item {
            LinenHood(Item.Properties settings) { super(settings); }

            @Override
            public void initializeClient(Consumer<IItemRenderProperties> out) {
                out.accept(new IItemRenderProperties() {
                    @Override
                    public HumanoidModel<?> getArmorModel(LivingEntity wearer, ItemStack item, EquipmentSlot slot, HumanoidModel<?> original) {
                        return null;
                    }
                });
            }
        }
    """.trimIndent()

    private val relocated = event.replace("forge.event.lifecycle.GatherDataEvent", "data.event.GatherDataEvent")
    private val fallback = armor.replace("client.IItemRenderProperties", "client.extensions.common.IClientItemExtensions")
        .replace("IItemRenderProperties", "IClientItemExtensions")
        .replace("getArmorModel(", "getHumanoidArmorModel(")
        .replace("return null;", "final HumanoidModel<?> modporterArmorEntryFallback = original;\n" +
            "                final HumanoidModel<?> modporterArmorResult = null;\n" +
            "                return modporterArmorResult == null ? modporterArmorEntryFallback : modporterArmorResult;")

    private fun checkCopy(
        temp: Path, source: String, expected: String, writable: Boolean, eventPass: Boolean,
    ) {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"))
        val input = temp.resolve("input")
        val output = temp.resolve("output")
        val base = if (eventPass) "LanternSource" else "LinenHood"
        val path = Path.of("src/main/java/sky/$base.java")
        Files.createDirectories(input.resolve(path).parent)
        val original = Files.writeString(input.resolve(path), source)
        val mode = if (writable) setOf(OWNER_READ, OWNER_WRITE) else setOf(OWNER_READ)
        Files.setPosixFilePermissions(original, mode)

        val options = PipelineOptions()
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val passes = Forge1182ToForge1192RulePackProvider().create(context, options)
        val pass = if (eventPass) passes.filterIsInstance<ForgeEventAccessors>().single()
            else passes.filterIsInstance<ForgeArmorItemExtensions>().single()
        val rule = if (eventPass) "forge-native-event-type" else "forge-humanoid-armor-fallback"
        val result = output.resolve(path)
        options.portOutput.copyForPort(input, output).use {
            assertFalse(Files.isSameFile(original, result))
            assertEquals(mode, Files.getPosixFilePermissions(result))
            val planOnly = pass.analyze(output)
            assertEquals(source, Files.readString(result))
            assertEquals(mode, Files.getPosixFilePermissions(result))
            val applied = pass.apply(output)
            assertEquals(planOnly, applied)
            assertEquals(0, applied.errorCount)
            assertEquals(if (source == expected) 1 else 0, applied.skipped.size)
            assertEquals(if (source == expected) emptyList() else listOf(rule), applied.changes.map { it.ruleId })
            assertEquals(expected, Files.readString(result))
            assertEquals(mode, Files.getPosixFilePermissions(result))
        }
        assertEquals(mode, Files.getPosixFilePermissions(result))
        assertEquals(source, Files.readString(original))
        assertEquals(mode, Files.getPosixFilePermissions(original))
    }

    @Test
    fun `event relocation edits the read-only copy but leaves its mode`(@TempDir temp: Path) =
        checkCopy(temp, event, relocated, writable = false, eventPass = true)

    @Test
    fun `event relocation retains the ordinary writable result`(@TempDir temp: Path) =
        checkCopy(temp, event, relocated, writable = true, eventPass = true)

    @Test
    fun `unbound event field still prevents relocation`(@TempDir temp: Path) {
        val source = event.replace("int seen;", "int seen;\n    private GatherDataEvent lastEvent;")
        checkCopy(temp, source, source, writable = false, eventPass = true)
    }

    @Test
    fun `armor conversion edits only the independent read-only copy`(@TempDir temp: Path) =
        checkCopy(temp, armor, fallback, writable = false, eventPass = false)

    @Test
    fun `armor conversion retains writable fallback text`(@TempDir temp: Path) =
        checkCopy(temp, armor, fallback, writable = true, eventPass = false)

    @Test
    fun `multiple armor hook statements still prevent edits`(@TempDir temp: Path) {
        val source = armor.replace("return null;", "if (original == null) return null;\n                return original;")
        checkCopy(temp, source, source, writable = false, eventPass = false)
    }
}
