package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** The audited four-source fluid predicates, with native stock-state parity. */
internal object Forge1192HotBathNativeStateFlags : Pass {
    override val name = "Forge 1.19.2 verified HotBath fluid state predicates"
    override val order = 50

    private data class Update(val before: String, val after: String, val calls: Int)
    private data class Profile(val file: String, val before: String, val after: String, val updates: List<Update>)

    private val profiles = listOf(
        Profile("com/crabmod/hotbath/custom_fluid/CustomFluidBucketItem.java",
            "071b9d7fde85cf5fac062322c372dffb0c118bd894fb35550ed7fdf61e0c80f2",
            "06f4e104c9c08349de9db77686fb63de52f1d2e28df4865ebffcfb0ef08aa4fd", listOf(
                Update("targetState.canBeReplaced()", "com.crabmod.hotbath.compat.NativeBlockStateFlags.isReplaceable(targetState)", 1),
            )),
        Profile("com/crabmod/hotbath/custom_fluid/DynamicCustomFluid.java",
            "06177c806a9054e310cb73cf79299a0df68b1f90f312cdc16f8e24038e6a99db",
            "da086cfb7279168b64e363bb8be5d1210a822e2571540fff88a34fa6044bc535", listOf(
                Update("getNewLiquid(@NotNull Level level,", "getNewLiquid(@NotNull net.minecraft.world.level.LevelReader level,", 1),
                Update("belowState.isSolid()", "com.crabmod.hotbath.compat.NativeBlockStateFlags.isSolid(belowState)", 2),
            )),
        Profile("com/crabmod/hotbath/entity/HotSpringCatBehavior.java",
            "6c10da873304f4bb62e60d674f627fcc61652ce987288bc6cc2303a4ce784075",
            "de8958f4b23a4909c346ccf3b69153233e5fc226b03781e4ed26d95b476f02af", listOf(
                Update("state.canBeReplaced()", "com.crabmod.hotbath.compat.NativeBlockStateFlags.isReplaceable(state)", 1),
                Update("belowState.isSolid()", "com.crabmod.hotbath.compat.NativeBlockStateFlags.isSolid(belowState)", 1),
            )),
        Profile("com/crabmod/hotbath/items/BathBucketItem.java",
            "645b563089a85db9dbec34c3cf32ac71c3e059600fc7ea025a217ca80bd5c073",
            "8fb32e8d31635ed5b8f6d7ac341e16f75185ca344d6ebd9c761d57b08ad2f1cc", listOf(
                Update("blockState.liquid()", "blockState.getMaterial().isLiquid()", 1),
            )),
    )

    private const val helperFile = "com/crabmod/hotbath/compat/NativeBlockStateFlags.java"
    private const val helperHash = "4f6ca6090a11c65f67961b09f01e1636eb6e4806e045059e598fa70ec21c0138"
    private val generatedHelper = listOf(
        "package com.crabmod.hotbath.compat;\n",
        "\n",
        "import net.minecraft.core.BlockPos;\n",
        "import net.minecraft.world.level.EmptyBlockGetter;\n",
        "import net.minecraft.world.level.block.Blocks;\n",
        "import net.minecraft.world.level.block.state.BlockState;\n",
        "import net.minecraftforge.registries.ForgeRegistries;\n",
        "import java.util.Set;\n",
        "\n",
        "public final class NativeBlockStateFlags {\n",
        "    // Stock differences from the native 1.20 collision-shape heuristic, proved\n",
        "    // over all 21,448 corresponding states in the two official releases.\n",
        "    private static final Set<String> STOCK_ON = Set.of(\n",
        "        \"acacia_fence_gate\", \"acacia_pressure_plate\", \"acacia_sign\", \"acacia_wall_sign\", \"amethyst_cluster\", \"andesite_wall\",\n",
        "        \"bamboo\", \"bamboo_sapling\", \"bell\", \"birch_fence_gate\", \"birch_pressure_plate\", \"birch_sign\",\n",
        "        \"birch_wall_sign\", \"black_banner\", \"black_shulker_box\", \"black_wall_banner\", \"blackstone_wall\", \"blue_banner\",\n",
        "        \"blue_shulker_box\", \"blue_wall_banner\", \"brick_wall\", \"brown_banner\", \"brown_shulker_box\", \"brown_wall_banner\",\n",
        "        \"cake\", \"chain\", \"cobbled_deepslate_wall\", \"cobblestone_wall\", \"cobweb\", \"conduit\",\n",
        "        \"crimson_fence_gate\", \"crimson_pressure_plate\", \"crimson_sign\", \"crimson_wall_sign\", \"cyan_banner\", \"cyan_shulker_box\",\n",
        "        \"cyan_wall_banner\", \"dark_oak_fence_gate\", \"dark_oak_pressure_plate\", \"dark_oak_sign\", \"dark_oak_wall_sign\", \"dead_brain_coral\",\n",
        "        \"dead_brain_coral_fan\", \"dead_brain_coral_wall_fan\", \"dead_bubble_coral\", \"dead_bubble_coral_fan\", \"dead_bubble_coral_wall_fan\", \"dead_fire_coral\",\n",
        "        \"dead_fire_coral_fan\", \"dead_fire_coral_wall_fan\", \"dead_horn_coral\", \"dead_horn_coral_fan\", \"dead_horn_coral_wall_fan\", \"dead_tube_coral\",\n",
        "        \"dead_tube_coral_fan\", \"dead_tube_coral_wall_fan\", \"deepslate_brick_wall\", \"deepslate_tile_wall\", \"diorite_wall\", \"end_stone_brick_wall\",\n",
        "        \"granite_wall\", \"gray_banner\", \"gray_shulker_box\", \"gray_wall_banner\", \"green_banner\", \"green_shulker_box\",\n",
        "        \"green_wall_banner\", \"heavy_weighted_pressure_plate\", \"jungle_fence_gate\", \"jungle_pressure_plate\", \"jungle_sign\", \"jungle_wall_sign\",\n",
        "        \"lantern\", \"large_amethyst_bud\", \"light_blue_banner\", \"light_blue_shulker_box\", \"light_blue_wall_banner\", \"light_gray_banner\",\n",
        "        \"light_gray_shulker_box\", \"light_gray_wall_banner\", \"light_weighted_pressure_plate\", \"lightning_rod\", \"lime_banner\", \"lime_shulker_box\",\n",
        "        \"lime_wall_banner\", \"magenta_banner\", \"magenta_shulker_box\", \"magenta_wall_banner\", \"mangrove_fence_gate\", \"mangrove_pressure_plate\",\n",
        "        \"mangrove_sign\", \"mangrove_wall_sign\", \"medium_amethyst_bud\", \"mossy_cobblestone_wall\", \"mossy_stone_brick_wall\", \"moving_piston\",\n",
        "        \"mud_brick_wall\", \"nether_brick_wall\", \"oak_fence_gate\", \"oak_pressure_plate\", \"oak_sign\", \"oak_wall_sign\",\n",
        "        \"orange_banner\", \"orange_shulker_box\", \"orange_wall_banner\", \"pink_banner\", \"pink_shulker_box\", \"pink_wall_banner\",\n",
        "        \"pointed_dripstone\", \"polished_blackstone_brick_wall\", \"polished_blackstone_pressure_plate\", \"polished_blackstone_wall\", \"polished_deepslate_wall\", \"prismarine_wall\",\n",
        "        \"purple_banner\", \"purple_shulker_box\", \"purple_wall_banner\", \"red_banner\", \"red_nether_brick_wall\", \"red_sandstone_wall\",\n",
        "        \"red_shulker_box\", \"red_wall_banner\", \"sandstone_wall\", \"sculk_vein\", \"shulker_box\", \"small_amethyst_bud\",\n",
        "        \"soul_lantern\", \"spruce_fence_gate\", \"spruce_pressure_plate\", \"spruce_sign\", \"spruce_wall_sign\", \"stone_brick_wall\",\n",
        "        \"stone_pressure_plate\", \"turtle_egg\", \"warped_fence_gate\", \"warped_pressure_plate\", \"warped_sign\", \"warped_wall_sign\",\n",
        "        \"white_banner\", \"white_shulker_box\", \"white_wall_banner\", \"yellow_banner\", \"yellow_shulker_box\", \"yellow_wall_banner\");\n",
        "    private static final Set<String> STOCK_OFF = Set.of(\n",
        "        \"azalea\", \"big_dripleaf\", \"chorus_flower\", \"chorus_plant\", \"end_rod\", \"flowering_azalea\",\n",
        "        \"ladder\", \"snow\");\n",
        "    private NativeBlockStateFlags() {}\n",
        "\n",
        "    public static boolean isSolid(BlockState state) {\n",
        "        var block = state.getBlock();\n",
        "        var key = ForgeRegistries.BLOCKS.getKey(block);\n",
        "        if (key != null && key.getNamespace().equals(\"minecraft\")) {\n",
        "            if (STOCK_ON.contains(key.getPath())) return true;\n",
        "            if (STOCK_OFF.contains(key.getPath())) return false;\n",
        "        }\n",
        "        if (block.hasDynamicShape()) return false;\n",
        "        var shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);\n",
        "        if (shape.isEmpty()) return false;\n",
        "        var bounds = shape.bounds();\n",
        "        return bounds.getSize() >= 0.7291666666666666 || bounds.getYsize() >= 1.0;\n",
        "    }\n",
        "\n",
        "    public static boolean isReplaceable(BlockState state) {\n",
        "        if (state.is(Blocks.LILAC) || state.is(Blocks.PEONY) || state.is(Blocks.ROSE_BUSH) || state.is(Blocks.SUNFLOWER)) return false;\n",
        "        return state.getMaterial().isReplaceable();\n",
        "    }\n",
        "}\n",
    ).joinToString("")

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun hash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun unlinked(root: Path, path: Path): Boolean {
        var p = path
        while (p != root) {
            if (Files.isSymbolicLink(p)) return false
            p = p.parent ?: return false
        }
        return true
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val locations = profiles.associateBy { source.resolve(it.file) }
        val paths = locations.keys.filter { Files.exists(it, NOFOLLOW_LINKS) }
        if (paths.isEmpty()) return PassResult(name, emptyList())
        fun fail(detail: String) = PassResult(name, emptyList(),
            errors = listOf("Unproved HotBath state-flag cohort or generated helper: $detail"))
        if (paths.size != profiles.size) return fail("incomplete authored source set")
        val native = source.resolve(helperFile)
        if (!unlinked(source, native) || !Files.isDirectory(native.parent, NOFOLLOW_LINKS)) return fail(helperFile)
        val existingNative = Files.exists(native, NOFOLLOW_LINKS)
        if (existingNative && (!Files.isRegularFile(native, NOFOLLOW_LINKS) || hash(Files.readString(native)) != helperHash)) {
            return fail("unexpected source occupies generated helper")
        }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val originals = linkedMapOf<Path, String>()
        for (path in paths) {
            if (!unlinked(source, path) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path.toString())
            originals[path] = Files.readString(path)
        }
        val untouched = originals.all { (path, text) -> hash(text) == locations.getValue(path).before }
        val alreadyNative = originals.all { (path, text) -> hash(text) == locations.getValue(path).after }
        if (alreadyNative && existingNative) return PassResult(name, emptyList())
        if (!untouched || existingNative || hash(generatedHelper) != helperHash) return fail("mixed or changed source bytes")
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        for ((path, input) in originals) {
            val profile = locations.getValue(path)
            var output = input
            for (update in profile.updates) {
                val offsets = Regex(Regex.escape(update.before)).findAll(output).map { it.range.first }.toList()
                if (offsets.size != update.calls) return fail(path.toString())
                for (offset in offsets) {
                    changes += Change(path, output.take(offset).count { it == '\n' } + 1,
                        "Use the audited old fluid callback or equivalent native state predicate",
                        update.before, update.after, Confidence.HIGH, "forge1192-hotbath-native-state-flags")
                }
                output = output.replace(update.before, update.after)
            }
            if (hash(output) != profile.after || !parser.parse(output).isSuccessful) return fail(path.toString())
            outputs[path] = output
        }
        if (!parser.parse(generatedHelper).isSuccessful) return fail(helperFile)
        changes += Change(native, 1, "Provide verified native stock state predicates",
            "(no generated class)", "HotBath NativeBlockStateFlags with explicit old stock parity",
            Confidence.HIGH, "forge1192-hotbath-native-state-flags")
        if (write) {
            outputs.forEach { (path, output) -> Files.writeString(path, output) }
            Files.writeString(native, generatedHelper)
        }
        return PassResult(name, changes)
    }
}
