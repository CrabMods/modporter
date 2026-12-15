package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class MenuProfessionNotificationTest {
    @TempDir lateinit var project: Path

    private val file get() = project.resolve("src/main/java/demo").createDirectories().resolve("Observer.java")
    private val pass = ForgeRegistrySubscribers()
    private val menu = "RegistryEvent.Register<MenuType<?>>"
    private val profession = "RegistryEvent.Register<VillagerProfession>"
    private val target = "net.minecraftforge.registries.RegisterEvent"
    private val selectors = "net.minecraftforge.registries.ForgeRegistries.Keys"

    private fun source() = """
        package demo;

        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "demo", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class Observer {
            private static int visits;
            @SubscribeEvent(receiveCanceled = true) public static void menus($menu open) { visits++; }
            @SubscribeEvent(receiveCanceled = true) public static void jobs($profession job) {
                visits += 2;
            }
            static void direct() { menus(null); jobs(null); }
        }
    """.trimIndent()

    private fun held(before: String) {
        file.writeText(before)
        val preview = pass.analyze(project)
        assertEquals(0, preview.changeCount)
        assertTrue(preview.skipped.isNotEmpty())
        assertEquals(before, file.readText())
        assertEquals(preview, pass.apply(project))
        assertEquals(before, file.readText())
    }

    @Test fun keysAreChosenFromThePayloadAndFilterOnlyNonnullDispatch() {
        val before = source()
        val after = before.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace(menu, target).replace(profession, target)
            .replace("visits++;", "if (open != null && open.getRegistryKey() != $selectors.MENU_TYPES) return; visits++;")
            .replace("visits += 2;",
                "if (job != null && job.getRegistryKey() != $selectors.VILLAGER_PROFESSIONS) return;\n        visits += 2;")
        file.writeText(before)
        val preview = pass.analyze(project)
        assertEquals(List(2) { "forge-filtered-registry-subscriber" }, preview.changes.map { it.ruleId })
        assertTrue(preview.skipped.isEmpty())
        assertEquals(before, file.readText())
        assertEquals(preview, pass.apply(project))
        assertEquals(after, file.readText())
        assertEquals(0, pass.apply(project).changeCount)
        assertEquals(after, file.readText())
    }

    @Test fun rawConcreteAndBoundedMenusAreNotTheRegistryPayload() {
        for (type in listOf("MenuType", "MenuType<Screen>", "MenuType<? extends Screen>", "MenuType<? super Screen>"))
            held(source().replace("MenuType<?>", type))
    }

    @Test fun aRegistryConsumerBlocksTheEntireSource() {
        held(source().replace("visits++;", "open.getRegistry().getValues();"))
        held(source().replace("visits += 2;", "job.getRegistry().register(farmer);")
            .replace("private static int", "private static VillagerProfession farmer;\n    private static int"))
        held(source().replace("visits += 2;", "java.util.function.Supplier<?> old = job::getRegistry;"))
        held(source().replace("visits++;", "ForgeRegistries.CONTAINERS.getValues();")
            .replace("import net.minecraftforge.fml",
                "import net.minecraftforge.registries.ForgeRegistries;\nimport net.minecraftforge.fml"))
        held(source().replace("visits += 2;", "PROFESSIONS.getValues();")
            .replace("import net.minecraftforge.fml",
                "import static net.minecraftforge.registries.ForgeRegistries.PROFESSIONS;\nimport net.minecraftforge.fml"))
    }

    @Test fun requiresExplicitStockTypesAndStaticModBusListeners() {
        held(source().replace("net.minecraft.world.inventory.MenuType", "other.MenuType"))
        held(source().replace("net.minecraft.world.inventory.MenuType", "net.minecraft.world.inventory.*"))
        held(source().replace("net.minecraft.world.entity.npc.VillagerProfession", "other.VillagerProfession"))
        held(source().replace("Bus.MOD", "Bus.FORGE"))
        held(source().replace("public static void jobs", "public void jobs"))
        held(source().replace("Observer {", "Observer { static class MenuType<T> {}"))
        held(source().replace("Observer {", "Observer { static class VillagerProfession {}"))
    }

    @Test fun generatedReplacementsDoNotCountAsPlatformPayloads() {
        val owner = project.resolve("src/generated/java/demo").createDirectories().resolve("Author.java")
        owner.writeText("package net.minecraft.world.inventory; class MenuType<T> {}")
        held(source())
        owner.writeText("package net.minecraft.world.entity.npc; class VillagerProfession {}")
        held(source())
    }
}
