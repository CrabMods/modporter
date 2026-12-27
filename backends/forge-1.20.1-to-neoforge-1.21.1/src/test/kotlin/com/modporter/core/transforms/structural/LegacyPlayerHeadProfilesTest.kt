package com.modporter.core.transforms.structural

import com.modporter.core.transforms.build.BuildSystemPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LegacyPlayerHeadProfilesTest {
    private val write = """head.getOrCreateTag().put("SkullOwner", NbtUtils.writeGameProfile(new CompoundTag(), owner))"""
    private val input = """
        package example;
        import com.mojang.authlib.GameProfile;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraft.nbt.CompoundTag;
        import net.minecraft.nbt.NbtUtils;
        class Test {
            void give(Player player) {
                ItemStack head = new ItemStack(Items.PLAYER_HEAD);
                GameProfile owner = player.getGameProfile();
                $write;
                give(head);
            }
        }
    """.trimIndent()

    @Test
    fun writesTheProfileComponentOnceAndKeepsTheInitializer() {
        for (player in listOf("player", "((Player) event.getEntity())")) {
            val source = input.replace("player.getGameProfile()", "$player.getGameProfile()")
            val expected = source.replace(write, "head.set(net.minecraft.core.component.DataComponents.PROFILE, " +
                "new net.minecraft.world.item.component.ResolvableProfile(owner))")
            val result = LegacyPlayerHeadProfiles.plan(source)
            assertTrue(result.refused.isEmpty())
            assertEquals(expected, result.text)
            assertEquals(result, LegacyPlayerHeadProfiles.plan(result.text))
        }
    }

    @Test
    fun unrelatedTagWritersAreNotProfileComponents() {
        for (other in listOf(
            input.replace("net.minecraft.nbt.NbtUtils", "example.NbtUtils"),
            input.replace("net.minecraft.world.item.ItemStack", "example.ItemStack"),
            input.replace("SkullOwner", "Other"),
            input.replace(write, "// $write"),
            input.replace("class Test {", "class Test { class NbtUtils {}")
        )) assertEquals(LegacyPlayerHeadProfiles.Plan(other, emptyList()), LegacyPlayerHeadProfiles.plan(other))
    }

    @Test
    fun unknownItemsNullableValuesAndObservableResultsAreRefused(@TempDir root: Path) {
        val pass = LegacyMigrationInventoryPrepass(BuildSystemPass())
        val file = root.resolve("src/main/java/example").createDirectories().resolve("Test.java")
        for (unsafe in listOf(
            input.replace("Items.PLAYER_HEAD", "Items.STONE"),
            input.replace("player.getGameProfile()", "maybeNull()"),
            input.replace(write, "owner = null; $write"),
            input.replace(write, "Object previous = $write"),
            input.replace("new CompoundTag()", "previous()"),
            input.replace("com.mojang.authlib.GameProfile", "example.GameProfile")
        )) {
            file.writeText(unsafe)
            assertEquals(unsafe, LegacyPlayerHeadProfiles.plan(unsafe).text)
            for (run in listOf(pass::analyze, pass::apply)) {
                val result = run(root)
                assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
                assertContains(result.errors.single(), "SkullOwner profile write")
                assertEquals(unsafe, file.readText())
            }
        }
    }
}
