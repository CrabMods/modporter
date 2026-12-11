package com.modporter.rules.forge189to1122

/** The existing Blocks catalogue for the compiler-verified opt-in route. */
internal object ForgeTypedBlocksFieldPlanner {
    val schema = TypedRegistryFieldSchema(
        owner = "net.minecraft.init.Blocks",
        descriptorRoot = "net.minecraft.block.",
        fields = listOf(
            NativeRegistryField("grass", "GRASS", "BlockGrass", "field_150349_c", "grass"),
            NativeRegistryField("dirt", "DIRT", "Block", "field_150346_d", "dirt"),
            NativeRegistryField("flowing_water", "FLOWING_WATER", "BlockDynamicLiquid", "field_150358_i", "flowing_water"),
            NativeRegistryField("water", "WATER", "BlockStaticLiquid", "field_150355_j", "water"),
            NativeRegistryField("sand", "SAND", "BlockSand", "field_150354_m", "sand"),
            NativeRegistryField("gravel", "GRAVEL", "Block", "field_150351_n", "gravel"),
            NativeRegistryField("vine", "VINE", "Block", "field_150395_bd", "vine"),
            NativeRegistryField("sapling", "SAPLING", "Block", "field_150345_g", "sapling"),
            NativeRegistryField("flowing_lava", "FLOWING_LAVA", "BlockDynamicLiquid", "field_150356_k", "flowing_lava"),
            NativeRegistryField("lava", "LAVA", "BlockStaticLiquid", "field_150353_l", "lava"),
            NativeRegistryField("log2", "LOG2", "Block", "field_150363_s", "log2"),
            NativeRegistryField("leaves2", "LEAVES2", "BlockLeaves", "field_150361_u", "leaves2")
        )
    )
}
