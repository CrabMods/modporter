package com.modporter.rules.legacy

import com.github.javaparser.StaticJavaParser

/** The exact RF Windmills 0.7c model registrations and resources. */
internal object Forge1710To189WindmillClientAssets {
    private val rotorNames = listOf("Iron", "Gold", "Nether", "Diamond", "Electrum", "Signalum", "Enderium")
    val sourceNames = listOf("blocks/WindmillBlock", "blocks/RotorBlock", "items/RFWItem", "proxy/CommonProxy",
        "proxy/ClientProxy", "RFWindmill", "lib/Util", "tileentities/TileEntityWindmillBlock",
        "tileentities/TileEntityRotorBlock", "recipes/ModRecipes")

    val texturePaths: List<String> = (1..4).map { "blocks/windmillBlock${it}Side.png" } +
        rotorNames.flatMap { listOf("items/rotor$it.png", "blocks/rotor$it.png") }

    private fun once(text: String, old: String, new: String): String {
        val count = text.windowed(old.length).count { it == old }
        require(count <= 1) { "Repeated RF migration anchor: $old" }
        if (count == 1) return text.replace(old, new)
        if (new.isNotEmpty()) require(new in text) { "Missing RF migration anchor: $old" }
        return text
    }

    private fun bareIcons(source: String, countField: String, rotate: Boolean): String {
        val s = source.replace(Regex("(?m)^import (?:net\\.minecraft\\.(?:client\\.renderer\\.texture\\.IIconRegister|util\\.IIcon)|net\\.minecraftforge\\.fml\\.relauncher\\.(?:Side|SideOnly));\\n"), "")
            .replace("    private IIcon[] icons;\n", "")
            .replace("        icons = new IIcon[$countField];\n", "")
            .replace(Regex("(?ms)^    @Override\\n    public void registerBlockIcons\\(IIconRegister pIconRegister\\) \\{.*?^    \\}\\n\\n    @SideOnly\\(Side\\.CLIENT\\)\\n    public IIcon getIcon\\(int pSide, int pMeta\\) \\{.*?^    \\}\\n"), "")
        require("IIcon" !in s) { "Unrecognized RF legacy block icon API" }
        val name = s.replace("this.setBlockName(", "this.setUnlocalizedName(")
        require("this.setUnlocalizedName(" in name)
        return if (rotate) name else name.replace("pItemStack.stackTagCompound", "pItemStack.getTagCompound()")
    }

    fun rewrite(owner: String, original: String): String {
        val source = when (owner) {
            "blocks/WindmillBlock" -> bareIcons(original, "maxMeta", false)
            "blocks/RotorBlock" -> bareIcons(original, "numIcons", true)
            "items/RFWItem" -> original.replace("        setTextureName(Constants.MODID + \":\" + name);\n", "").also {
                require("setTextureName(" !in it && "GameRegistry.registerItem(this, name);" in it)
            }
            "proxy/CommonProxy" -> once(original, "public class CommonProxy {\n\n    public void registerTileEntities()",
                "public class CommonProxy {\n\n    public void registerModels() {}\n\n    public void registerTileEntities()")
            "proxy/ClientProxy" -> once(original, "public class ClientProxy extends CommonProxy {\n\n    public void registerTileEntities()",
                """public class ClientProxy extends CommonProxy {

    @Override
    public void registerModels() {
        final net.minecraft.block.Block windmill = com.piepenguin.rfwindmill.blocks.ModBlocks.windmillBlock;
        final net.minecraft.block.Block rotor = com.piepenguin.rfwindmill.blocks.ModBlocks.rotorBlock1;
        net.minecraftforge.client.model.ModelLoader.setCustomStateMapper(windmill,
            new net.minecraft.client.renderer.block.statemap.StateMapperBase() {
                @Override
                protected net.minecraft.client.resources.model.ModelResourceLocation getModelResourceLocation(
                    net.minecraft.block.state.IBlockState state) {
                    return model("rf_windmill", "tier=" + windmill.getMetaFromState(state));
                }
            });
        net.minecraftforge.client.model.ModelLoader.setCustomStateMapper(rotor,
            new net.minecraft.client.renderer.block.statemap.StateMapperBase() {
                @Override
                protected net.minecraft.client.resources.model.ModelResourceLocation getModelResourceLocation(
                    net.minecraft.block.state.IBlockState state) {
                    return model("rf_rotor", "material=" + rotorName(rotor.getMetaFromState(state) >> 2));
                }
            });
        for (int meta = 0; meta < 4; ++meta)
            itemModel(net.minecraft.item.Item.getItemFromBlock(windmill), meta, "rf_windmill_" + meta);
        for (int meta = 0; meta < 16; ++meta)
            itemModel(net.minecraft.item.Item.getItemFromBlock(rotor), meta, "rf_rotor_" + rotorName(meta >> 2));
        com.piepenguin.rfwindmill.items.RFWItem[] rotors = {
            com.piepenguin.rfwindmill.items.ModItems.rotor1,
            com.piepenguin.rfwindmill.items.ModItems.rotor2,
            com.piepenguin.rfwindmill.items.ModItems.rotor3,
            com.piepenguin.rfwindmill.items.ModItems.rotor4
        };
        for (com.piepenguin.rfwindmill.items.RFWItem part : rotors) {
            net.minecraftforge.fml.common.registry.GameRegistry.UniqueIdentifier id =
                net.minecraftforge.fml.common.registry.GameRegistry.findUniqueIdentifierFor(part);
            if (id == null || !"rfwindmill".equals(id.modId))
                throw new IllegalStateException("Unregistered RF Windmills rotor item");
            itemModel(part, 0, "rf_rotor_" + id.name.toLowerCase(java.util.Locale.ROOT));
        }
    }

    private static String rotorName(int material) {
        return com.piepenguin.rfwindmill.blocks.RotorBlock.getMaterialName(material).toLowerCase(java.util.Locale.ROOT);
    }

    private static net.minecraft.client.resources.model.ModelResourceLocation model(String name, String variant) {
        return new net.minecraft.client.resources.model.ModelResourceLocation("rfwindmill:" + name, variant);
    }

    private static void itemModel(net.minecraft.item.Item item, int meta, String name) {
        net.minecraftforge.client.model.ModelLoader.setCustomModelResourceLocation(item, meta, model(name, "inventory"));
    }

    public void registerTileEntities()""")
            "RFWindmill" -> once(original, "        ModItems.init();\n    }",
                "        ModItems.init();\n        proxy.registerModels();\n    }")
            "lib/Util" -> once(original, ".canWrench(pPlayer, pX, pY, pZ)",
                ".canWrench(pPlayer, new net.minecraft.util.BlockPos(pX, pY, pZ))")
            "tileentities/TileEntityWindmillBlock", "tileentities/TileEntityRotorBlock" ->
                once(original, "pPacket.func_148857_g()", "pPacket.getNbtCompound()")
            "recipes/ModRecipes" -> if ("makeVanillaRecipesRequiredForUnknownThermalExpansionAliases();" in original) original else {
                // The old registerCustomItemStack aliases are NOT equivalent to direct item IDs.
                // Keep the supported no-TE / forced-vanilla path and fail deliberately otherwise.
                val start = original.indexOf("    private static void registerThermalExpansionTurbines() {")
                require(start >= 0)
                val method = StaticJavaParser.parse(original).findAll(
                    com.github.javaparser.ast.body.MethodDeclaration::class.java
                ).single { it.nameAsString == "registerThermalExpansionTurbines" }
                val endLine = method.end.orElseThrow().line
                val end = original.splitToSequence('\n').take(endLine).sumOf { it.length + 1 } - 1
                require(original.substring(start, end).contains("GameRegistry.findItemStack("))
                original.substring(0, start) + """    private static void registerThermalExpansionTurbines() {
        makeVanillaRecipesRequiredForUnknownThermalExpansionAliases();
    }

    private static void makeVanillaRecipesRequiredForUnknownThermalExpansionAliases() {
        throw new IllegalStateException("RF Windmills 1.8.9: Thermal Expansion stack aliases are not migrated; enable vanilla recipes.");
    }""" + original.substring(end)
            }
            else -> error("Unexpected RF source $owner")
        }
        StaticJavaParser.parse(source)
        return source
    }

    fun json(): Map<String, String> = buildMap {
        val windmill = (0..3).joinToString(",") { "\"tier=$it\":{\"model\":\"rfwindmill:rf_windmill_$it\"}" }
        val rotor = rotorNames.joinToString(",") {
            val model = "rotor$it".lowercase(java.util.Locale.ROOT)
            "\"material=$model\":{\"model\":\"rfwindmill:rf_rotor_$model\"}"
        }
        put("blockstates/rf_windmill.json", "{\"variants\":{$windmill}}")
        put("blockstates/rf_rotor.json", "{\"variants\":{$rotor}}")
        for (tier in 0..3) {
            put("models/block/rf_windmill_$tier.json",
                """{"parent":"block/cube_all","textures":{"all":"rfwindmill:blocks/windmillBlock${tier + 1}Side"}}""")
            put("models/item/rf_windmill_$tier.json", """{"parent":"rfwindmill:block/rf_windmill_$tier"}""")
        }
        for (part in rotorNames) {
            val name = "rotor$part"
            val id = "rf_rotor_${name.lowercase(java.util.Locale.ROOT)}"
            put("models/block/$id.json", """{"parent":"block/cube_all","textures":{"all":"rfwindmill:blocks/$name"}}""")
            // In 1.8.9 the vanilla flat item model uses the built-in generated parent.
            put("models/item/$id.json", """{"parent":"builtin/generated","textures":{"layer0":"rfwindmill:items/$name"}}""")
        }
    }.mapValues { it.value + "\n" }
}
